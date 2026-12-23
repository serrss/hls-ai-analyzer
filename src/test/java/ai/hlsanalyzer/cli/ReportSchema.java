package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.report.JsonRenderer;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** JSON Schema of the report, made from the records that Jackson writes. */
final class ReportSchema {

  private static final ObjectMapper JSON = new ObjectMapper();
  private final Map<String, ObjectNode> definitions = new TreeMap<>();

  static ObjectNode create() {
    ReportSchema s = new ReportSchema();
    ObjectNode root = JSON.createObjectNode();
    root.put("$schema", "https://json-schema.org/draft/2020-12/schema");
    root.put("$id", "https://hls-ai-analyzer.com/report.schema.json");
    root.put("title", "Report of HLS AI Analyzer");
    root.put("description", "What --format json writes. With --streams it is the overview of all streams. New fields can come with any "
        + "version, so ignore those you don't know.");
    root.put("type", "object");
    root.putArray("required").add("schemaVersion");
    root.putObject("properties").putObject("schemaVersion").put("const", JsonRenderer.SCHEMA_VERSION);
    ArrayNode any = root.putArray("anyOf");
    any.add(s.of(AnalysisReport.class, false));
    any.add(s.of(Overview.class, false));
    ObjectNode defs = root.putObject("$defs");
    s.definitions.forEach(defs::set);
    return root;
  }

  private ObjectNode of(Type type, boolean nullable) {
    ObjectNode n = JSON.createObjectNode();
    if (type instanceof ParameterizedType p) {
      Class<?> raw = (Class<?>) p.getRawType();
      if (Collection.class.isAssignableFrom(raw)) {
        type(n, "array", nullable).set("items", of(p.getActualTypeArguments()[0], false));
      } else if (Map.class.isAssignableFrom(raw)) {
        type(n, "object", nullable).set("additionalProperties", of(p.getActualTypeArguments()[1], false));
      } else {
        throw new IllegalArgumentException("unknown type " + type);
      }
      return n;
    }
    Class<?> c = (Class<?>) type;
    if (c.isRecord()) {
      String name = c.getName().replaceAll(".*\\.", "").replace("$", "");
      if (!definitions.containsKey(name)) {
        definitions.put(name, JSON.createObjectNode()); // before its fields, which can refer to it
        definitions.put(name, record(c));
      }
      n.put("$ref", "#/$defs/" + name);
      if (nullable) {
        ObjectNode either = JSON.createObjectNode();
        either.putArray("anyOf").add(n).add(JSON.createObjectNode().put("type", "null"));
        return either;
      }
      return n;
    }
    if (c.isEnum()) {
      ArrayNode values = type(n, "string", nullable).putArray("enum");
      Arrays.stream(c.getEnumConstants()).forEach(v -> values.add(((Enum<?>) v).name()));
      if (nullable) {
        values.addNull();
      }
      return n;
    }
    if (c == String.class) {
      return type(n, "string", nullable);
    }
    if (c == Instant.class) {
      return type(n, "string", nullable).put("format", "date-time");
    }
    if (c == boolean.class || c == Boolean.class) {
      return type(n, "boolean", nullable);
    }
    if (c == int.class || c == long.class || c == Integer.class || c == Long.class) {
      return type(n, "integer", nullable);
    }
    if (c == double.class || c == Double.class) {
      return type(n, "number", nullable);
    }
    if (c == Object.class) {
      return n;
    }
    throw new IllegalArgumentException("unknown type " + type);
  }

  private static ObjectNode type(ObjectNode n, String type, boolean nullable) {
    if (nullable) {
      n.putArray("type").add(type).add("null");
    } else {
      n.put("type", type);
    }
    return n;
  }

  private ObjectNode record(Class<?> c) {
    ObjectNode n = JSON.createObjectNode().put("type", "object");
    ArrayNode required = n.putArray("required");
    ObjectNode properties = n.putObject("properties");
    JsonIgnoreProperties ignored = c.getAnnotation(JsonIgnoreProperties.class);
    boolean leavesOutNull = c.isAnnotationPresent(JsonInclude.class);
    for (RecordComponent f : c.getRecordComponents()) {
      if (f.getAccessor().isAnnotationPresent(JsonIgnore.class)
          || ignored != null && List.of(ignored.value()).contains(f.getName())) {
        continue;
      }
      boolean always = f.getType().isPrimitive();
      if (always) {
        required.add(f.getName());
      }
      properties.set(f.getName(), of(f.getGenericType(), !always && !leavesOutNull));
    }
    return n;
  }
}
