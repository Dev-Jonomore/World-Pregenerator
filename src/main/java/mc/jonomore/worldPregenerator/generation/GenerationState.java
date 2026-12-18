package mc.jonomore.worldPregenerator.generation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class GenerationState {
    private int currentIndex = 0;
    private int totalSeeds = 0;
    private int successCount = 0;
    private int failureCount = 0;
    private long startTime = 0;
    private final List<FailedSeedEntry> failedSeeds = new ArrayList<>();
    private String currentStep = "IDLE";
    private String currentWorldName = null;
    private File currentWorldFolder = null;
    private String pendingManhuntYml;
    /** True while the queue is drained and the task is polling the seeds file for more. */
    private boolean waitingForSeeds = false;

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(File.class, (JsonSerializer<File>) (src, _, _) -> new JsonPrimitive(src.getPath()))
            .registerTypeAdapter(File.class, (JsonDeserializer<File>) (json, _, _) -> new File(json.getAsString()))
            .registerTypeAdapter(
                    new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType(),
                    new FieldsMapAdapter())
            .setPrettyPrinting()
            .create();

    /**
     * SeedEntry.fields is a {@code Map<String, Object>} of captured template values. Gson's
     * default Object handling reads every JSON number back as a Double, so a long field such
     * as 9007199254740993 silently rounds to ...992 when a failed seed is retried after a
     * restart. This adapter writes integral numbers as plain integers and reads them back as
     * Long (nested maps/lists included), so they survive state.json exactly. Existing state
     * files hold the same plain numbers and read back the same way; fractional numbers stay
     * Double.
     */
    private static final class FieldsMapAdapter extends TypeAdapter<Map<String, Object>> {
        @Override
        public void write(JsonWriter out, Map<String, Object> map) throws IOException {
            if (map == null) {
                out.nullValue();
                return;
            }
            // Gson omits named null members unless serializeNulls is on; scope it to this
            // adapter so explicit null field values survive instead of being dropped
            boolean previous = out.getSerializeNulls();
            out.setSerializeNulls(true);
            try {
                out.beginObject();
                for (Map.Entry<String, Object> entry : map.entrySet()) {
                    out.name(entry.getKey());
                    writeValue(out, entry.getValue());
                }
                out.endObject();
            } finally {
                out.setSerializeNulls(previous);
            }
        }

        private void writeValue(JsonWriter out, Object value) throws IOException {
            switch (value) {
                case null -> out.nullValue();
                case String s -> out.value(s);
                case Boolean b -> out.value(b);
                case Double d -> {
                    if (!Double.isFinite(d)) {
                        throw new IOException("Cannot store non-finite field value " + d);
                    }
                    out.value(d);
                }
                case Float f -> {
                    if (!Float.isFinite(f)) {
                        throw new IOException("Cannot store non-finite field value " + f);
                    }
                    out.value(f.doubleValue());
                }
                case java.math.BigDecimal bd -> out.value(bd);
                case java.math.BigInteger bi -> out.value(bi);
                case Number n -> out.value(n.longValue());
                case Map<?, ?> nested -> {
                    out.beginObject();
                    for (Map.Entry<?, ?> entry : nested.entrySet()) {
                        out.name(String.valueOf(entry.getKey()));
                        writeValue(out, entry.getValue());
                    }
                    out.endObject();
                }
                case Collection<?> items -> {
                    out.beginArray();
                    for (Object item : items) writeValue(out, item);
                    out.endArray();
                }
                default -> throw new IOException(
                    "Unsupported field value type " + value.getClass().getName()
                        + "; fields hold captured long/int/double/boolean/string/list/map values");
            }
        }

        @Override
        public Map<String, Object> read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            in.beginObject();
            while (in.hasNext()) {
                map.put(in.nextName(), readValue(in));
            }
            in.endObject();
            return map;
        }

        private Object readValue(JsonReader in) throws IOException {
            return switch (in.peek()) {
                case BEGIN_OBJECT -> read(in);
                case BEGIN_ARRAY -> {
                    List<Object> items = new ArrayList<>();
                    in.beginArray();
                    while (in.hasNext()) items.add(readValue(in));
                    in.endArray();
                    yield items;
                }
                case STRING -> in.nextString();
                case BOOLEAN -> in.nextBoolean();
                case NULL -> {
                    in.nextNull();
                    yield null;
                }
                case NUMBER -> {
                    String raw = in.nextString();
                    try {
                        yield Long.parseLong(raw);
                    } catch (NumberFormatException notIntegral) {
                        yield Double.parseDouble(raw);
                    }
                }
                default -> throw new IOException("Unexpected token in fields: " + in.peek());
            };
        }
    }

    public GenerationState() {}

    public void save(File stateFile) throws IOException {
        try (Writer writer = new FileWriter(stateFile)) {
            GSON.toJson(this, writer);
        }
    }

    public static GenerationState load(File stateFile) throws IOException {
        try (Reader reader = new FileReader(stateFile)) {
            return GSON.fromJson(reader, GenerationState.class);
        }
    }

    // Getters and Setters
    public int getCurrentIndex() { return currentIndex; }
    public void setCurrentIndex(int currentIndex) { this.currentIndex = currentIndex; }

    public int getTotalSeeds() { return totalSeeds; }
    public void setTotalSeeds(int totalSeeds) { this.totalSeeds = totalSeeds; }

    public int getSuccessCount() { return successCount; }
    public void setSuccessCount(int successCount) { this.successCount = successCount; }

    public int getFailureCount() { return failureCount; }
    public void setFailureCount(int failureCount) { this.failureCount = failureCount; }

    public long getStartTime() { return startTime; }
    public void setStartTime(long startTime) { this.startTime = startTime; }

    public List<FailedSeedEntry> getFailedSeeds() { return failedSeeds; }
    public void addFailedSeed(FailedSeedEntry entry) { this.failedSeeds.add(entry); }

    public String getCurrentStep() { return currentStep; }
    public void setCurrentStep(String currentStep) { this.currentStep = currentStep; }

    public String getCurrentWorldName() { return currentWorldName; }
    public void setCurrentWorldName(String currentWorldName) { this.currentWorldName = currentWorldName; }

    public File getCurrentWorldFolder() { return currentWorldFolder; }
    public void setCurrentWorldFolder(File currentWorldFolder) { this.currentWorldFolder = currentWorldFolder; }

    public String getPendingManhuntYml() { return pendingManhuntYml; }
    public void setPendingManhuntYml(String mYaml) { this.pendingManhuntYml = mYaml; }

    public boolean isWaitingForSeeds() { return waitingForSeeds; }
    public void setWaitingForSeeds(boolean waitingForSeeds) { this.waitingForSeeds = waitingForSeeds; }

    public double getProgress() {
        if (totalSeeds == 0) return 0;
        return (double) currentIndex / totalSeeds;
    }

    public long estimateTimeRemaining() {
        if (currentIndex == 0 || startTime == 0) return -1;
        long elapsed = System.currentTimeMillis() - startTime;
        double timePerWorld = (double) elapsed / currentIndex;
        return (long) (timePerWorld * (totalSeeds - currentIndex));
    }
}
