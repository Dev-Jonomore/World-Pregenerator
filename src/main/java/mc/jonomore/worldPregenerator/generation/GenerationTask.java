package mc.jonomore.worldPregenerator.generation;

import mc.jonomore.worldPregenerator.GenerationConstants;
import mc.jonomore.worldPregenerator.WorldPregenerator;
import mc.jonomore.worldPregenerator.config.ConfigManager;
import mc.jonomore.worldPregenerator.logic.BukkitBlockView;
import mc.jonomore.worldPregenerator.logic.SpawnVerifier;
import mc.jonomore.worldPregenerator.logic.StructureFinder;
import mc.jonomore.worldPregenerator.util.FileUtils;
import mc.jonomore.worldPregenerator.template.TemplateException;
import mc.jonomore.worldPregenerator.template.TemplateSet;
import mc.jonomore.worldPregenerator.util.ManhuntYaml;
import org.bukkit.*;
import org.bukkit.scheduler.BukkitTask;
import org.jspecify.annotations.NonNull;
import org.popcraft.chunky.api.ChunkyAPI;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class GenerationTask {

  public enum Step {
    CREATE_WORLD,
    GENERATE_CHUNKS,
    PREPARE_WORLD,
    ZIP_EXPORT,
    WRITE_COMPLETED,
    CLEANUP,
    COMPLETE
  }

  private final WorldPregenerator plugin;
  private final java.util.logging.Logger logger;
  private final ConfigManager config;
  /** Append-only: indices already consumed must stay put so a resumed run keeps its place. */
  private final List<SeedEntry> seeds;
  private final Set<Long> completedSeeds;
  private final ChunkyAPI chunky;
  private final StructureFinder structureFinder;
  private final SpawnVerifier spawnVerifier;
  private final ErrorHandler errorHandler;
  private final GenerationState state;
  private final File stateFile;
  private final File completedSeedsFile;

  private int retryCount = 0;
  private int worldsInCurrentBatch = 0;
  private boolean interrupted = false;
  /** World whose Chunky task we're waiting on; set on the main thread, read from Chunky's. */
  private volatile String awaitingWorld = null;
  private final boolean testMode;
  /** Whether to fold seeds appended to the seeds file into this run as it goes. */
  private final boolean watchSeeds;
  private BukkitTask scheduledTask = null;

  public GenerationTask(
      WorldPregenerator plugin,
      List<SeedEntry> seeds,
      Set<Long> completedSeeds,
      ChunkyAPI chunky,
      GenerationState state,
      boolean testMode,
      boolean watchSeeds
  ) {
    this.plugin = plugin;
    config = plugin.config;
    logger = plugin.getLogger();
    this.seeds = new ArrayList<>(seeds);
    this.completedSeeds = completedSeeds;
    this.state = state;
    stateFile = new File(plugin.getDataFolder(), GenerationConstants.STATE_FILE_NAME);
    completedSeedsFile = new File(plugin.getDataFolder(), GenerationConstants.COMPLETED_SEEDS_FILE_NAME);
    this.chunky = chunky;
    errorHandler = new ErrorHandler(logger);
    spawnVerifier = config.isSpawnVerificationEnabled()
        ? new SpawnVerifier(config.getRespawnRadius(), config.getMinValidFraction(), config.getSnapRadius())
        : null;
    structureFinder = new StructureFinder(
        logger,
        config.getStructureFinderStructures(),
        config.isStructureFinderWhitelist(),
        config.getStructureFinderSearchRadius()
    );
    this.state.setTotalSeeds(this.seeds.size());
    this.testMode = testMode;
    this.watchSeeds = watchSeeds;

    // Ensure starting step is set if it's IDLE or invalid
    if (state.getCurrentStep() == null || "IDLE".equals(state.getCurrentStep())) {
      state.setCurrentStep(Step.CREATE_WORLD.name());
    }
  }

  /**
   * @return true once every seed in this task has been processed
   */
  public boolean isFinished() {
    return state.getCurrentIndex() >= seeds.size();
  }

  public boolean isTestMode() {
    return testMode;
  }

  public void start() {
    if (isFinished()) {
      logger.warning("Generation task has already processed all of its seeds.");
      plugin.running = false;
      return;
    }
    interrupted = false;
    if (state.getStartTime() == 0) {
      state.setStartTime(System.currentTimeMillis());
    }
    logger.info("Starting/Resuming generation at seed index " + state.getCurrentIndex() + " (seed: " + seeds.get(state.getCurrentIndex()).seed() + ")");
    dispatch();
  }

  public void stop() {
    interrupted = true;
    state.setWaitingForSeeds(false);
    if (scheduledTask != null) {
      scheduledTask.cancel();
      scheduledTask = null;
    }
    if (state.getCurrentWorldName() != null) {
      chunky.cancelTask(state.getCurrentWorldName());
    }
    saveState();
    logger.info("Generation stopped by user.");
  }

  public void reset() {
    stop();
    if (state.getCurrentWorldName() != null) {
      String worldName = state.getCurrentWorldName();
      World world = Bukkit.getWorld(worldName);
      if (world != null) Bukkit.unloadWorld(world, false);
      // Guarded separately from the name: Gson leaves a field absent from state.json null without
      // complaining, so a state file written by an older version can carry a name and no folder
      File folder = state.getCurrentWorldFolder();
      if (folder == null) {
        logger.warning("No world folder recorded for " + worldName + "; skipping its deletion.");
      } else {
        Path worldFolder = folder.toPath();
        if (Files.exists(worldFolder)) {
          FileUtils.deleteDirectoryWithRetry(worldFolder, logger, null);
        }
      }
    }
    state.setCurrentIndex(0);
    state.setSuccessCount(0);
    state.setFailureCount(0);
    state.setStartTime(0);
    state.getFailedSeeds().clear();
    state.setCurrentStep(Step.CREATE_WORLD.name());
    state.setCurrentWorldName(null);
    state.setCurrentWorldFolder(null);
    saveState();
    logger.info("Generation reset.");
  }

  private void dispatch() {
    if (interrupted) return;

    if (state.getCurrentIndex() >= seeds.size()) {
      onQueueExhausted();
      return;
    }

    Step step;
    try {
      step = Step.valueOf(state.getCurrentStep());
    } catch (IllegalArgumentException | NullPointerException e) {
      step = Step.CREATE_WORLD;
      state.setCurrentStep(step.name());
    }

    switch (step) {
      case CREATE_WORLD -> handleCreateWorld();
      case GENERATE_CHUNKS -> handleGenerateChunks();
      case PREPARE_WORLD -> handlePrepareWorld();
      case ZIP_EXPORT -> handleZipExport();
      case WRITE_COMPLETED -> handleWriteCompleted();
      case CLEANUP -> handleCleanup();
      case COMPLETE -> handleComplete();
    }
  }

  private void advance(Step next) {
    state.setCurrentStep(next.name());
    saveState();
    dispatch();
  }

  private void handleCreateWorld() {
    Bukkit.getScheduler().runTask(plugin, () -> {
      try {
        SeedEntry seedEntry = seeds.get(state.getCurrentIndex());
        String worldName = "world_" + state.getCurrentIndex();

        logger.info("Step: CREATE_WORLD for " + worldName);

        World world = Bukkit.getWorld(worldName);
        if (world == null) {
          world = new WorldCreator(worldName)
              .seed(seedEntry.seed())
              .environment(World.Environment.NORMAL)
              .createWorld();
        }

        if (world == null) throw new RuntimeException("Failed to create world " + worldName);

        world.setDifficulty(Difficulty.EASY);
        // Frozen while generating; turned back on before export. Mob spawning stays on: turning
        // off spawn_mobs also stops the animals that chunks get once, when they're generated.
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        state.setCurrentWorldName(world.getName());
        state.setCurrentWorldFolder(world.getWorldFolder());

        advance(Step.GENERATE_CHUNKS);
      } catch (Exception e) {
        handleError(e);
      }
    });
  }

  private void handleGenerateChunks() {
    // Chunky identifies worlds by name (it calls Bukkit's Server#getWorld(String)), not by
    // namespaced key; passing a key like "minecraft:world_0" silently starts no task
    final String targetWorld = state.getCurrentWorldName();
    if (targetWorld == null) {
      state.setCurrentStep(Step.CREATE_WORLD.name());
      dispatch();
      return;
    }

    logger.info("Step: GENERATE_CHUNKS for " + targetWorld);
    awaitingWorld = targetWorld;

    Bukkit.getScheduler().runTask(plugin, () -> {
      World world = Bukkit.getWorld(targetWorld);
      if (world == null) {
        handleError(new RuntimeException("World " + targetWorld + " not found for generation"));
        return;
      }

      if (!chunky.isRunning(targetWorld)) {
        GenerationArea area = generationArea(world, seeds.get(state.getCurrentIndex()));
        logger.info("Pregenerating a " + area.shape() + " around " + (int) area.centerX() + ", " + (int) area.centerZ()
            + " (radius " + (int) area.radiusX() + " x " + (int) area.radiusZ() + ")");
        chunky.startTask(
            targetWorld,
            area.shape(),
            area.centerX(),
            area.centerZ(),
            area.radiusX(),
            area.radiusZ(),
            "concentric"
        );
      }
    });
  }

  /**
   * Called by the plugin's single Chunky listener (see WorldPregenerator#chunky) whenever any
   * Chunky task finishes, possibly from Chunky's own thread.
   */
  public void onGenerationComplete(String world) {
    if (interrupted || !world.equals(awaitingWorld)) return;
    awaitingWorld = null; // Only advance once per world
    logger.info("Generation complete for " + world);
    Bukkit.getScheduler().runTask(plugin, () -> advance(Step.PREPARE_WORLD));
  }

  private void handlePrepareWorld() {
    Bukkit.getScheduler().runTask(plugin, () -> {
      String worldName = state.getCurrentWorldName();
      if (worldName == null) {
        state.setCurrentStep(Step.CREATE_WORLD.name());
        dispatch();
        return;
      }

      logger.info("Step: PREPARE_WORLD for " + worldName);
      try {
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
          world = new WorldCreator(worldName).createWorld();
        }
        if (world == null) throw new RuntimeException("World " + worldName + " not loaded for preparation");

        SeedEntry seedEntry = seeds.get(state.getCurrentIndex());
        state.setPendingManhuntYml(renderManhuntYml(world, seedEntry));

        // The zip keeps the world's game rules, so it shouldn't ship with time and weather frozen
        world.setGameRule(GameRules.ADVANCE_TIME, true);
        world.setGameRule(GameRules.ADVANCE_WEATHER, true);

        // Save and Unload
        world.save();
        Bukkit.unloadWorld(world, true);
        logger.info("World " + worldName + " prepared and unloaded.");

        advance(Step.ZIP_EXPORT);
      } catch (Exception e) {
        handleError(e);
      }
    });
  }

  private void handleZipExport() {
    logger.info("Step: ZIP_EXPORT for " + state.getCurrentWorldName());

    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
      try {
        SeedEntry seedEntry = seeds.get(state.getCurrentIndex());
        String worldName = state.getCurrentWorldName();
        File worldFolder = state.getCurrentWorldFolder();

        if (worldName == null || worldFolder == null) {
          throw new IOException("World state missing for ZIP_EXPORT");
        }

        if (!Files.isDirectory(worldFolder.toPath())) {
          throw new IOException("Dimension folder not found: " + worldFolder);
        }

        Path exportPath = Paths.get(config.getExportPath());
        Files.createDirectories(exportPath);

        Path zipFile = exportPath.resolve(zipName(seedEntry));

        // Idempotency: validate existing zip before re-zipping
        if (Files.exists(zipFile)) {
          try {
            FileUtils.verifyZip(zipFile);
            logger.info("Valid zip already exists for seed " + seedEntry.seed() + ", skipping.");
            Bukkit.getScheduler().runTask(plugin, () -> advance(Step.WRITE_COMPLETED));
            return;
          } catch (IOException e) {
            logger.warning("Existing zip invalid, re-zipping: " + zipFile.getFileName());
            Files.deleteIfExists(zipFile);
          }
        }

        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(zipFile)))) {
          Files.walkFileTree(worldFolder.toPath(), new SimpleFileVisitor<>() {
            @Override
            public @NonNull FileVisitResult preVisitDirectory(@NonNull Path dir, @NonNull BasicFileAttributes attrs) throws IOException {
              if (!dir.equals(worldFolder.toPath())) {
                String entryName = worldName + '/' + worldFolder.toPath().relativize(dir).toString().replace('\\', '/') + '/';
                zos.putNextEntry(new ZipEntry(entryName));
                zos.closeEntry();
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public @NonNull FileVisitResult visitFile(@NonNull Path file, @NonNull BasicFileAttributes attrs) throws IOException {
              String entryName = worldName + '/' + worldFolder.toPath().relativize(file).toString().replace('\\', '/');
              zos.putNextEntry(new ZipEntry(entryName));
              try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                in.transferTo(zos);
              }
              zos.closeEntry();
              return FileVisitResult.CONTINUE;
            }

            @Override
            public @NonNull FileVisitResult visitFileFailed(@NonNull Path file, @NonNull IOException exc) throws IOException {
              throw exc;
            }
          });

          String manhuntYml = state.getPendingManhuntYml();
          zos.putNextEntry(new ZipEntry(GenerationConstants.MANHUNT_YML_FILE_NAME));
          zos.write(manhuntYml.getBytes(StandardCharsets.UTF_8));
          zos.closeEntry();
        }
        FileUtils.verifyZip(zipFile);
        logger.info("Successfully zipped and verified: " + zipFile.getFileName());

        Bukkit.getScheduler().runTask(plugin, () -> advance(Step.WRITE_COMPLETED));

      } catch (Exception e) {
        // Delete partial zip on failure
        try {
          SeedEntry seedEntry = seeds.get(state.getCurrentIndex());
          Path zipFile = Paths.get(config.getExportPath(), zipName(seedEntry));
          Files.deleteIfExists(zipFile);
        } catch (Exception ignored) {}

        Bukkit.getScheduler().runTask(plugin, () -> handleError(e));
      }
    });
  }

  private void handleWriteCompleted() {
    logger.info("Step: WRITE_COMPLETED");
    final int index = state.getCurrentIndex();
    final SeedEntry seedEntry = seeds.get(index);
    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
      synchronized (completedSeeds) {
        try {
          if (!completedSeeds.contains(seedEntry.seed())) {
            Files.writeString(
                completedSeedsFile.toPath(),
                seedEntry.seed() + "\n",
                StandardOpenOption.APPEND,
                StandardOpenOption.CREATE
            );
            completedSeeds.add(seedEntry.seed());
          }
          Bukkit.getScheduler().runTask(plugin, () -> advance(Step.CLEANUP));
        } catch (IOException e) {
          Bukkit.getScheduler().runTask(plugin, () -> handleError(e));
        }
      }
    });
  }

  private void handleCleanup() {
    logger.info("Step: CLEANUP for " + state.getCurrentWorldName());
    Bukkit.getScheduler().runTask(plugin, () -> {
      // A seed skipped mid-way (e.g. during PREPARE_WORLD) can leave its world loaded
      World world = state.getCurrentWorldName() != null ? Bukkit.getWorld(state.getCurrentWorldName()) : null;
      if (world != null) Bukkit.unloadWorld(world, false);

      Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
        Path dimensionFolder = state.getCurrentWorldFolder().toPath();
        FileUtils.deleteDirectoryWithRetry(dimensionFolder, logger, success -> Bukkit.getScheduler().runTask(plugin, () -> {
          if (success) advance(Step.COMPLETE);
          else handleError(new RuntimeException("Failed to delete dimension folder: " + dimensionFolder));
        }));
      });
    });
  }

  /**
   * {@code <seed>.zip}: one zip per seed across every server, and distinct from the prod pool's
   * older {@code <seed>_<server-id>.zip} files.
   */
  static String zipName(SeedEntry seed) {
    return seed.seed() + ".zip";
  }

  private void handleComplete() {
    logger.info("Step: COMPLETE for seed index " + state.getCurrentIndex());

    if (testMode) {
      long totalTime = System.currentTimeMillis() - state.getStartTime();
      SeedEntry seed = seeds.getFirst();
      World world = Bukkit.getWorld(state.getCurrentWorldName());
      Path zipFile = Paths.get(config.getExportPath(), zipName(seed));

      logger.info("=== test-one results ===");
      logger.info("Seed: " + seed.seed());
      logger.info("Spawn: " + (world != null ?
          world.getSpawnLocation().getBlockX() + ", " +
              world.getSpawnLocation().getBlockY() + ", " +
              world.getSpawnLocation().getBlockZ() : "unknown"));
      logger.info("Total time: " + totalTime + "ms");

      try {
        long zipSize = Files.size(zipFile);
        logger.info("Zip size: " + String.format("%.2f", zipSize / 1_048_576.0) + " MB");
        try (ZipFile zf = new ZipFile(zipFile.toFile())) {
          logger.info("Zip entries: " + zf.size());
        }
      } catch (IOException e) {
        logger.warning("Could not read zip metrics: " + e.getMessage());
      }

      logger.info("=======================");
    }

    state.setSuccessCount(state.getSuccessCount() + 1);
    state.setCurrentIndex(state.getCurrentIndex() + 1);
    state.setCurrentWorldName(null);
    state.setCurrentWorldFolder(null);
    state.setPendingManhuntYml(null);
    state.setCurrentStep(Step.CREATE_WORLD.name());
    worldsInCurrentBatch++;
    retryCount = 0;
    saveState();


    if (state.getCurrentIndex() >= seeds.size()) {
      onQueueExhausted();
      return;
    }

    long delay;
    if (worldsInCurrentBatch >= config.getWorldsPerBatch()) {
      worldsInCurrentBatch = 0;
      delay = config.getPauseBetweenBatches() * 20L;
      logger.info("Batch complete. Pausing for " + config.getPauseBetweenBatches() + " seconds...");
    } else {
      delay = config.getWorldDelayTicks();
    }

    scheduledTask = Bukkit.getScheduler().runTaskLater(plugin, this::refreshThenDispatch, delay);
  }

  /**
   * New seeds from a re-read of the seeds file: the ones not already queued and not already
   * exported. Seeds are matched by value, so re-listing a seed with different spawn points does
   * not queue it again, and a seed repeated within the file is only taken once.
   */
  static List<SeedEntry> newSeeds(List<SeedEntry> queued, Set<Long> completed, List<SeedEntry> fresh) {
    Set<Long> known = new HashSet<>(completed);
    for (SeedEntry entry : queued) known.add(entry.seed());

    List<SeedEntry> added = new ArrayList<>();
    for (SeedEntry entry : fresh) {
      if (known.add(entry.seed())) added.add(entry);
    }
    return added;
  }

  /**
   * Re-reads the seeds file off the main thread and appends whatever is new to the queue, then
   * hands the number appended to {@code then} on the main thread. An unreadable file is treated
   * as "nothing new" rather than as an empty list, so a transient IO error can't end a run.
   */
  private void refreshSeeds(IntConsumer then) {
    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
      List<SeedEntry> fresh;
      try {
        plugin.refreshTemplatesForSeedRefresh();
        fresh = plugin.readSeedsChecked();
      } catch (IOException e) {
        logger.warning("Could not re-read the seeds file, keeping the current queue: " + e.getMessage());
        Bukkit.getScheduler().runTask(plugin, () -> then.accept(0));
        return;
      }

      Bukkit.getScheduler().runTask(plugin, () -> {
        if (interrupted) return;
        List<SeedEntry> added;
        // completedSeeds is mutated from the async WRITE_COMPLETED step
        synchronized (completedSeeds) {
          added = newSeeds(seeds, completedSeeds, fresh);
        }
        if (!added.isEmpty()) {
          seeds.addAll(added);
          state.setTotalSeeds(seeds.size());
        }
        then.accept(added.size());
      });
    });
  }

  /** Between worlds: pick up anything appended to the seeds file, then run the next seed. */
  private void refreshThenDispatch() {
    if (interrupted) return;
    if (!watchSeeds) {
      dispatch();
      return;
    }
    refreshSeeds(added -> {
      if (added > 0) {
        logger.info("Picked up " + added + " new seed(s) from the seeds file (" + seeds.size() + " queued).");
        saveState();
      }
      dispatch();
    });
  }

  /**
   * The queue is drained. Depending on config this ends the run, or re-reads the seeds file and
   * keeps waiting for more to be appended.
   */
  private void onQueueExhausted() {
    if (interrupted) return;
    if (!watchSeeds) {
      finishRun();
      return;
    }

    refreshSeeds(added -> {
      if (interrupted) return;
      if (added > 0) {
        logger.info("Picked up " + added + " new seed(s) from the seeds file (" + seeds.size() + " queued).");
        state.setWaitingForSeeds(false);
        saveState();
        dispatch();
        return;
      }

      long pollSeconds = config.getSeedListIdlePollSeconds();
      if (pollSeconds <= 0) {
        finishRun();
        return;
      }

      if (!state.isWaitingForSeeds()) {
        state.setWaitingForSeeds(true);
        logger.info("Seed list drained. Watching " + config.getSeedsFile()
            + " for more seeds every " + pollSeconds + "s. /wp stop to end the run.");
        saveState();
      }
      scheduledTask = Bukkit.getScheduler().runTaskLater(plugin, this::onQueueExhausted, pollSeconds * 20L);
    });
  }

  private void finishRun() {
    logger.info("All worlds generated successfully!");
    plugin.running = false;
    state.setWaitingForSeeds(false);
    state.setCurrentStep("COMPLETED");
    saveState();
  }

  private void handleError(Exception e) {
    if (interrupted) return;
    ErrorHandler.ErrorCategory category = errorHandler.categorize(e);
    errorHandler.handleError(e, "generation pipeline step: " + state.getCurrentStep());

    if (category == ErrorHandler.ErrorCategory.FATAL) {
      logger.severe("Fatal error. Stopping generation.");
      plugin.running = false;
      saveState();
    } else if (category == ErrorHandler.ErrorCategory.RECOVERABLE && retryCount < GenerationConstants.MAX_RETRIES_PER_SEED) {
      retryCount++;
      logger.info("Recoverable error. Retry " + retryCount + "/" + GenerationConstants.MAX_RETRIES_PER_SEED + " for seed index " + state.getCurrentIndex());
      scheduledTask = Bukkit.getScheduler().runTaskLater(plugin, this::dispatch, config.getWorldDelayTicks());
    } else {
      state.setFailureCount(state.getFailureCount() + 1);
      SeedEntry seedEntry = seeds.get(state.getCurrentIndex());
      state.addFailedSeed(new FailedSeedEntry(seedEntry, e.getMessage() != null ? e.getMessage() : e.toString()));
      logger.warning("Skipping seed " + seedEntry.seed() + " due to persistent errors.");

      // Advance to cleanup to remove any partial files before moving to next seed
      state.setCurrentStep(Step.CLEANUP.name());
      saveState();
      dispatch();
    }
  }

  private GenerationArea generationArea(World world, SeedEntry seed) {
    if (config.getGenerationArea() == ConfigManager.GenerationAreaMode.SPAWN_POINTS && !seed.spawnPoints().isEmpty()) {
      return GenerationArea.aroundSpawnPoints(seed.spawnPoints(), config.getSpawnPointsMargin());
    }
    Location spawn = world.getSpawnLocation();
    return GenerationArea.aroundWorldSpawn(spawn.getX(), spawn.getZ(), config.getGenerationRadius());
  }

  /**
   * Renders manhunt.yml from the output template and validates the rendered text by parsing it
   * back, so a template that produces invalid YAML (or drops worlds.overworld / the spawn
   * points, changes the seed/world, or renames the spawn x/y/z keys) fails this seed instead
   * of shipping a broken zip.
   * IllegalArgumentException: ErrorHandler skips the seed rather than retrying or stopping.
   */
  private String renderManhuntYml(World world, SeedEntry seed) {
    ManhuntYaml values = buildManhuntYml(world, seed);
    TemplateSet templates = plugin.templates();
    if (templates == null) {
      throw new IllegalArgumentException("Templates are not loaded; fix the template files and /wp reload");
    }
    String rendered;
    try {
      rendered = templates.output().render(values.contextMap(), seed.fields());
    } catch (TemplateException e) {
      throw new IllegalArgumentException(
          "manhunt_template.yml could not render manhunt.yml for seed " + seed.seed() + ": " + e.getMessage(), e);
    }
    ManhuntYaml parsed;
    try {
      parsed = ManhuntYaml.fromString(rendered);
    } catch (IOException e) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered invalid manhunt.yml for seed " + seed.seed() + ": " + e.getMessage(), e);
    }
    validateRenderedManhunt(values, parsed);
    return rendered;
  }

  /**
   * Checks the parsed-back manhunt.yml against the values that were rendered. Coordinates are
   * compared point by point, in order: a template that renames the x/y/z keys would otherwise
   * parse back with every spawn at 0,0,0 and ship a broken zip. Nearest-structure and
   * verification may be omitted by the template, but when rendered they must match the
   * computed values; worlds.nether/end must match exactly (both null in pregenerator zips).
   */
  static void validateRenderedManhunt(ManhuntYaml values, ManhuntYaml parsed) {
    if (parsed.spawnPoints() == null || parsed.spawnPoints().isEmpty()) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered manhunt.yml with no spawn points for seed " + values.seed());
    }
    if (parsed.spawnPoints().size() != values.spawnPoints().size()) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered " + parsed.spawnPoints().size()
              + " spawn point(s) for seed " + values.seed() + ", expected "
              + values.spawnPoints().size());
    }
    for (int i = 0; i < values.spawnPoints().size(); i++) {
      ManhuntYaml.SpawnPoint expected = values.spawnPoints().get(i);
      ManhuntYaml.SpawnPoint rendered = parsed.spawnPoints().get(i);
      if (rendered == null) {
        throw new IllegalArgumentException(
            "manhunt_template.yml rendered spawn point " + (i + 1) + " as null for seed "
                + values.seed() + ", expected "
                + expected.x() + "," + expected.y() + "," + expected.z());
      }
      if (rendered.x() != expected.x() || rendered.y() != expected.y()
          || rendered.z() != expected.z()) {
        throw new IllegalArgumentException(
            "manhunt_template.yml rendered spawn point " + (i + 1) + " as "
                + rendered.x() + "," + rendered.y() + "," + rendered.z() + " for seed "
                + values.seed() + ", expected "
                + expected.x() + "," + expected.y() + "," + expected.z()
                + " (are the x/y/z keys renamed in the template?)");
      }
    }
    for (int i = 0; i < values.spawnPoints().size(); i++) {
      ManhuntYaml.SpawnPoint expected = values.spawnPoints().get(i);
      ManhuntYaml.SpawnPoint rendered = parsed.spawnPoints().get(i);
      if (rendered.nearestStructure() != null
          && !rendered.nearestStructure().equals(expected.nearestStructure())) {
        throw new IllegalArgumentException(
            "manhunt_template.yml rendered nearest-structure " + rendered.nearestStructure()
                + " for spawn point " + (i + 1) + " of seed " + values.seed()
                + ", expected " + expected.nearestStructure());
      }
      if (rendered.verification() != null
          && !rendered.verification().equals(expected.verification())) {
        throw new IllegalArgumentException(
            "manhunt_template.yml rendered verification " + rendered.verification()
                + " for spawn point " + (i + 1) + " of seed " + values.seed()
                + ", expected " + expected.verification());
      }
    }
    if (parsed.seed() != values.seed()) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered seed " + parsed.seed() + " for seed " + values.seed());
    }
    String renderedOverworld = parsed.worlds() == null ? null : parsed.worlds().overworld();
    String renderedNether = parsed.worlds() == null ? null : parsed.worlds().nether();
    String renderedEnd = parsed.worlds() == null ? null : parsed.worlds().end();
    if (!java.util.Objects.equals(values.worlds().nether(), renderedNether)
        || !java.util.Objects.equals(values.worlds().end(), renderedEnd)) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered worlds.nether/end \"" + renderedNether + "\"/\""
              + renderedEnd + "\" for seed " + values.seed() + ", expected \""
              + values.worlds().nether() + "\"/\"" + values.worlds().end() + "\"");
    }
    if (!values.worlds().overworld().equals(renderedOverworld)) {
      throw new IllegalArgumentException(
          "manhunt_template.yml rendered worlds.overworld \"" + renderedOverworld
              + "\" instead of \"" + values.worlds().overworld() + "\"");
    }
  }

  private ManhuntYaml buildManhuntYml(World world, SeedEntry seed) {
    List<ManhuntYaml.SpawnPoint> spawnPoints = new ArrayList<>();
    BukkitBlockView view = new BukkitBlockView(world);
    for (SpawnPoint given : seed.spawnPoints()) {
      SpawnPoint point = given;
      ManhuntYaml.Verification verification = null;
      if (spawnVerifier != null) {
        SpawnVerifier.Result result = spawnVerifier.verify(view, given);
        String where = given.x() + ", " + given.y() + ", " + given.z();
        switch (result.status()) {
          case OK -> logger.info("Spawn point " + where + " OK ("
              + result.validColumns() + "/" + result.totalColumns() + " valid landing columns)");
          case ADJUSTED -> {
            point = result.point();
            logger.info("Spawn point " + where + " moved to " + point.x() + ", " + point.y() + ", " + point.z() + " ("
                + result.validColumns() + "/" + result.totalColumns() + " valid landing columns)");
            verification = new ManhuntYaml.Verification(result.status().name(),
                new ManhuntYaml.Position(given.x(), given.y(), given.z()));
          }
          case FAILED -> {
            logger.warning("Spawn point " + where + " dropped: only " + result.validColumns() + "/" + result.totalColumns()
                + " valid landing columns and no valid spot within " + config.getSnapRadius() + " blocks");
            continue;
          }
        }
      }

      Location origin = new Location(world, point.x(), point.y(), point.z());
      StructureFinder.Result structure = structureFinder.findNearest(world, origin);
      ManhuntYaml.NearestStructure nearest = null;
      if (structure != null) {
        logger.info("Nearest structure to spawn point " + point.x() + ", " + point.y() + ", " + point.z() + ": "
            + structure.type() + " at " + structure.x() + ", " + structure.z() + " (" + structure.direction() + ")");
        nearest = new ManhuntYaml.NearestStructure(structure.type(), structure.x(), structure.z(), structure.direction());
      } else {
        logger.warning("No matching structure within " + config.getStructureFinderSearchRadius()
            + " blocks of spawn point " + point.x() + ", " + point.y() + ", " + point.z() + " in " + world.getName());
      }
      spawnPoints.add(new ManhuntYaml.SpawnPoint(point.x(), point.y(), point.z(), nearest, verification));
    }
    if (spawnPoints.isEmpty()) {
      // Not IllegalStateException: ErrorHandler treats that as fatal, but this only skips the seed
      throw new IllegalArgumentException("No valid spawn points for seed " + seed.seed());
    }

    return new ManhuntYaml(
        seed.seed(),
        spawnPoints,
        config.getGenerationRadius(),
        new ManhuntYaml.Worlds(world.getName(), null, null)
    );
  }

  private void saveState() {
    try {
      state.save(stateFile);
    } catch (IOException e) {
      logger.log(Level.SEVERE, "CRITICAL: State persistence failure - cannot continue safely", e);
      stop();
      throw new RuntimeException("State persistence failure", e);
    }
  }

  public GenerationState getState() {
    return state;
  }
}
