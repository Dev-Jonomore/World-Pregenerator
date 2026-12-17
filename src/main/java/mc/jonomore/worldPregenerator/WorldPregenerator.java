package mc.jonomore.worldPregenerator;

import mc.jonomore.worldPregenerator.config.ConfigManager;
import mc.jonomore.worldPregenerator.generation.FailedSeedEntry;
import mc.jonomore.worldPregenerator.generation.GenerationState;
import mc.jonomore.worldPregenerator.generation.GenerationTask;
import mc.jonomore.worldPregenerator.generation.SeedEntry;
import mc.jonomore.worldPregenerator.generation.SeedParser;
import mc.jonomore.worldPregenerator.template.TemplateException;
import mc.jonomore.worldPregenerator.template.TemplateSet;
import mc.jonomore.worldPregenerator.util.FileUtils;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.popcraft.chunky.api.ChunkyAPI;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;

public final class WorldPregenerator extends JavaPlugin {

  public ConfigManager config;
  public boolean running = false;
  /** Compiled seeds/manhunt templates; null when they failed to load, which blocks starting. */
  private volatile TemplateSet templates = null;
  GenerationState state = null;
  // Read from Chunky's thread by the completion listener
  private volatile GenerationTask task = null;
  /** The Chunky instance our single completion listener is registered with. */
  private ChunkyAPI listenedChunky = null;

  public void start() {
    if (running) {
      getLogger().warning("Generation already running!");
      return;
    }

    // A finished task (including a completed test-one) can't be resumed; start a new one
    if (task != null && task.isFinished()) {
      if (task.isTestMode()) state = null;
      task = null;
    }

    if (!reloadTemplates()) return;

    if (task == null) {
      getLogger().info("No task found, creating a new one.");
      List<SeedEntry> allSeeds = readSeeds();
      if (allSeeds.isEmpty()) {
        getLogger().warning("No seeds found in file!");
        return;
      }
      
      java.util.Set<Long> completedSeeds = loadCompletedSeeds();
      List<SeedEntry> seedsToProcess = allSeeds.stream()
              .filter(s -> !completedSeeds.contains(s.seed()))
              .toList();
      
      if (seedsToProcess.isEmpty()) {
          getLogger().info("All seeds have already been completed according to completed.txt");
          return;
      }

      ChunkyAPI chunky = chunky();
      if (chunky == null) {
        getLogger().severe("Chunky API not found! Make sure Chunky plugin is installed.");
        return;
      }
      
      if (state == null) {
          state = new GenerationState();
      }

      state.setCurrentIndex(0);
      task = new GenerationTask(this, seedsToProcess, completedSeeds, chunky, state, false, config.isSeedListWatch());
    }

    running = true;
    task.start();
  }

  public void retry() {
    if (running) {
      getLogger().warning("Generation already running!");
      return;
    }

    if (state == null || state.getFailedSeeds().isEmpty()) {
      getLogger().warning("No failed seeds to retry!");
      return;
    }

    if (!reloadTemplates()) return;

    List<SeedEntry> failedSeeds = state.getFailedSeeds().stream()
      .map(FailedSeedEntry::seedEntry)
      .toList();
    getLogger().info("Retrying generation for " + failedSeeds.size() + " failed seeds.");

    ChunkyAPI chunky = chunky();
    if (chunky == null) {
      getLogger().severe("Chunky API not found! Make sure Chunky plugin is installed.");
      return;
    }

    java.util.Set<Long> completedSeeds = loadCompletedSeeds();

    // Reset state for the retry run
    state.getFailedSeeds().clear();
    state.setCurrentIndex(0);
    state.setSuccessCount(0);
    state.setFailureCount(0);
    state.setStartTime(System.currentTimeMillis());
    state.setCurrentStep("RETRYING_FAILED");

    // A retry works through a fixed list of past failures; new seeds are not folded into it
    task = new GenerationTask(this, failedSeeds, completedSeeds, chunky, state, false, false);
    running = true;
    task.start();
  }

  /** The currently loaded templates, or null if they failed to load. */
  public TemplateSet templates() {
    return templates;
  }

  /** Deploys the bundled templates if missing; existing files are never overwritten. */
  public void deployTemplates() {
    saveResource(TemplateSet.SEEDS_TEMPLATE_FILE, false);
    saveResource(TemplateSet.MANHUNT_TEMPLATE_FILE, false);
  }

  /**
   * Deploys and (re)loads both templates.
   *
   * @return true if they compiled; on failure the previous templates (if any) are kept and the
   *     error is logged, so a caller starting a run can refuse to start
   */
  public boolean reloadTemplates() {
    deployTemplates();
    try {
      templates = TemplateSet.load(getDataFolder().toPath());
      return true;
    } catch (TemplateException e) {
      getLogger().severe("Invalid template: " + e.getMessage());
      return false;
    }
  }

  /**
   * Mid-run template refresh, mirroring the seeds-file refresh: a template that no longer
   * compiles keeps the last good one and only logs a warning, so a bad edit can't end a run.
   */
  public void refreshTemplatesForSeedRefresh() {
    deployTemplates();
    try {
      templates = TemplateSet.load(getDataFolder().toPath());
    } catch (TemplateException e) {
      getLogger().warning("Templates no longer compile, keeping the last good ones: " + e.getMessage());
    }
  }

  private java.util.Set<Long> loadCompletedSeeds() {
    File completedFile = new File(getDataFolder(), GenerationConstants.COMPLETED_SEEDS_FILE_NAME);
    if (!completedFile.exists()) return new java.util.HashSet<>();

    try (java.util.stream.Stream<String> lines = Files.lines(completedFile.toPath())) {
      return lines.map(String::trim)
        .filter(line -> !line.isEmpty())
        .map(line -> {
          try {
            return Long.parseLong(line);
          } catch (NumberFormatException e) {
            getLogger().warning("Failed to parse seed in completed.txt: " + line);
            return null;
          }
        })
        .filter(java.util.Objects::nonNull)
        .collect(java.util.stream.Collectors.toSet());
    } catch (IOException e) {
      getLogger().log(Level.SEVERE, "Failed to load completed seeds", e);
      return new java.util.HashSet<>();
    }
  }

  public void stop() {
    if (!running) {
      getLogger().warning("No generation is running!");
    } else {
      running = false;
      if (task != null) {
        task.stop();
      }
    }
  }

  public void reset() {
    if (task != null) {
      task.reset();
      task = null;
      state = null;
      running = false;

      File stateFile = new File(getDataFolder(), GenerationConstants.STATE_FILE_NAME);
      if (stateFile.exists()) stateFile.delete();

      File completedFile = new File(getDataFolder(), GenerationConstants.COMPLETED_SEEDS_FILE_NAME);
      if (completedFile.exists()) completedFile.delete();
    } else {
      getLogger().warning("No task to reset!");
    }
  }

  private List<SeedEntry> readSeeds() {
    try {
      return readSeedsChecked();
    } catch (IOException e) {
      getLogger().severe("Error reading seeds: " + e.getMessage());
      return Collections.emptyList();
    }
  }

  /**
   * Reads and parses the seeds file. Unparseable lines are logged and skipped, but an IO failure
   * is thrown rather than reported as an empty file: a caller refreshing a live queue has to be
   * able to tell "no new seeds" from "couldn't read the file".
   *
   * @throws IOException if the seeds file can't be read
   */
  public List<SeedEntry> readSeedsChecked() throws IOException {
    try (java.util.stream.Stream<String> lines = Files.lines(Paths.get(config.getSeedsFile()))) {
      return lines.filter(line -> !line.isBlank())
        .map(line -> {
          try {
            TemplateSet current = templates;
            if (current == null) throw new IllegalArgumentException("Templates are not loaded; fix the template files and /wp reload");
            return SeedParser.parse(line, current.input());
          } catch (IllegalArgumentException e) {
            getLogger().warning(e.getMessage());
            return null;
          }
        })
        .filter(java.util.Objects::nonNull)
        .toList();
    }
  }

  @Override
  public void onEnable() {
    config = new ConfigManager(this);
    if (!reloadTemplates()) {
      getLogger().severe("Templates failed to load; generation will not start until they are fixed and reloaded with /wp reload.");
    }
    
    loadState();
    
    this.getLifecycleManager().registerEventHandler(
        LifecycleEvents.COMMANDS,
        commands -> commands.registrar().register(
            WPCommands.createCommand(this),
            List.of("wp", "worldpregen")
        )
    );

    if (state != null && state.getCurrentIndex() > 0 && !"COMPLETED".equals(state.getCurrentStep())) {
      getLogger().info("Found previous generation state. You can resume with /wp start");

      // Cleanup partial world if it exists
      if (state.getCurrentWorldName() != null) {
        String worldName = state.getCurrentWorldName();
        File worldFolder = new File(getServer().getWorldContainer(), worldName);
        if (worldFolder.exists()) {
          getLogger().info("Cleaning up partial world from previous run: " + worldName);
          Bukkit.getScheduler().runTaskLater(this, () -> {
            World world = Bukkit.getWorld(worldName);
            if (world != null) {
              Bukkit.unloadWorld(world, false);
            }
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
              try {
                FileUtils.deleteDirectory(worldFolder.toPath());
                getLogger().info("Successfully cleaned up " + worldName);
              } catch (IOException e) {
                getLogger().log(Level.SEVERE, "Failed to cleanup partial world " + worldName, e);
              }
            });
            state.setCurrentStep("CREATE_WORLD");
          }, 20L); // Wait a bit for server to fully start
        }
      }
    }

    getLogger().info("WorldPregenerator enabled!");
  }

  @Override
  public void onDisable() {
    if (running && task != null) {
      getLogger().info("Stopping generation due to plugin disable...");
      task.stop();
      running = false;
    }
  }
  
  private void loadState() {
    File stateFile = new File(getDataFolder(), GenerationConstants.STATE_FILE_NAME);
    if (stateFile.exists()) {
      try {
        state = GenerationState.load(stateFile);
        getLogger().info("Loaded generation state from " + GenerationConstants.STATE_FILE_NAME);
      } catch (Exception e) {
        getLogger().log(Level.SEVERE, "Failed to load generation state. The state file might be corrupt or using an older format.", e);
        // We could potentially rename the corrupt file here to prevent infinite loop
        stateFile.renameTo(new File(getDataFolder(), GenerationConstants.STATE_FILE_NAME + ".corrupt"));
      }
    }
  }

  /**
   * Loads the Chunky API and makes sure our completion listener is registered with it. Chunky has
   * no way to remove a listener, so it's registered once and forwards to whichever task is current,
   * instead of each world adding one that lives forever.
   */
  private ChunkyAPI chunky() {
    ChunkyAPI chunky = getServer().getServicesManager().load(ChunkyAPI.class);
    if (chunky != null && chunky != listenedChunky) {
      chunky.onGenerationComplete(event -> {
        GenerationTask current = task;
        if (current != null) current.onGenerationComplete(event.world());
      });
      listenedChunky = chunky;
    }
    return chunky;
  }

  public void testOne(Long seedOverride) {
    if (running) {
      getLogger().warning("Generation already running!");
      return;
    }

    if (!reloadTemplates()) return;

    List<SeedEntry> allSeeds = readSeeds();
    SeedEntry testSeed;

    if (seedOverride != null) {
      testSeed = new SeedEntry(seedOverride, List.of());
    } else if (!allSeeds.isEmpty()) {
      testSeed = allSeeds.getFirst();
    } else {
      testSeed = new SeedEntry(42L, List.of());
    }

    getLogger().info("Starting test-one for seed: " + testSeed.seed());

    ChunkyAPI chunky = chunky();
    if (chunky == null) {
      getLogger().severe("Chunky API not found!");
      return;
    }

    state = new GenerationState();
    task = new GenerationTask(this, List.of(testSeed), new java.util.HashSet<>(), chunky, state, true, false);
    running = true;
    task.start();
  }
}
