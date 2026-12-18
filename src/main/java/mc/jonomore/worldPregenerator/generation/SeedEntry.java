package mc.jonomore.worldPregenerator.generation;

import java.util.List;
import java.util.Map;

/**
 * Represents a seed with the spawn points available in its world.
 *
 * @param fields every value captured from the seeds line by the input template, keyed by
 *     shared-field identity (e.g. {@code seeds_template.yml#placeholders.structure}); the output
 *     template receives a captured value only for placeholders that reference the same identity
 */
public record SeedEntry(long seed, List<SpawnPoint> spawnPoints, Map<String, Object> fields) {
    public SeedEntry(long seed, List<SpawnPoint> spawnPoints, Map<String, Object> fields) {
        this.seed = seed;
        this.spawnPoints = spawnPoints == null ? List.of() : List.copyOf(spawnPoints);
        // Not Map.copyOf: it rejects null values, which a hand-edited state.json can carry,
        // and scrambles key order. An unmodifiable LinkedHashMap copy keeps both.
        this.fields = fields == null
            ? Map.of()
            : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fields));
    }

    public SeedEntry(long seed, List<SpawnPoint> spawnPoints) {
        this(seed, spawnPoints, Map.of());
    }
}
