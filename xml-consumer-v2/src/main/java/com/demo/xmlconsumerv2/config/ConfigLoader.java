package com.demo.xmlconsumerv2.config;

import com.demo.xmlconsumerv2.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumerv2.config.ConfigModels.LineSeparatorPolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.OnMultiplePolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumerv2.schema.FieldType;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog.CategoryContract;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads declarative JSON configurations for the source schema contract, global relation DAG,
 * reusable field groups, and consumer specifications.
 */
public final class ConfigLoader {

    @SuppressWarnings("unchecked")
    public SourceSchemaCatalog loadSourceSchema(Path path) throws IOException {
        Map<String, Object> root = SimpleJsonParser.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        boolean strict = getBoolean(root, "strictFieldValidation", true);
        Object rawCats = root.get("categories");
        if (!(rawCats instanceof Map<?, ?> catMap)) {
            throw new IllegalArgumentException("xml-schema.json missing 'categories' object");
        }
        Map<String, CategoryContract> contracts = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : catMap.entrySet()) {
            String catName = entry.getKey().toString();
            if (!(entry.getValue() instanceof Map<?, ?> specRaw)) {
                throw new IllegalArgumentException("Expected object for category '" + catName + "'");
            }
            Map<String, Object> spec = (Map<String, Object>) specRaw;
            List<String> allowPrefixes = getStringList(spec, "allowPrefixes");
            Map<String, FieldType> fields = new LinkedHashMap<>();
            Object fieldsObj = spec.get("fields");
            if (fieldsObj instanceof Map<?, ?> fm) {
                for (Map.Entry<?, ?> fe : fm.entrySet()) {
                    fields.put(fe.getKey().toString(),
                            FieldType.fromString(fe.getValue() == null ? null : fe.getValue().toString()));
                }
            }
            contracts.put(catName, new CategoryContract(catName, fields, allowPrefixes));
        }
        return new SourceSchemaCatalog(strict, contracts);
    }

    public DomainRelationCatalog loadDomainRelations(Path path) throws IOException {
        Map<String, Object> root = SimpleJsonParser.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        String baseCategory = requireString(root, "baseCategory");
        String baseAlias = getString(root, "baseAlias", "a");
        List<RelationSpec> relations = parseRelations(getListOfMaps(root, "relations"));
        return new DomainRelationCatalog(baseCategory, baseAlias, relations);
    }

    public FieldGroupCatalog loadFieldGroups(Path path) throws IOException {
        Map<String, Object> root = SimpleJsonParser.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        Map<String, List<ColumnSpec>> groups = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : root.entrySet()) {
            groups.put(entry.getKey(), parseColumns(asListOfMaps(entry.getValue(), entry.getKey())));
        }
        return new FieldGroupCatalog(groups);
    }

    public ConsumerSpec loadConsumer(Path path, FieldGroupCatalog groups) throws IOException {
        Map<String, Object> root = SimpleJsonParser.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        return parseConsumer(root, groups);
    }

    public ConsumerSpec parseConsumer(Map<String, Object> root, FieldGroupCatalog groups) {
        String consumerId = requireString(root, "consumerId");
        String baseCategory = getString(root, "baseCategory", null);
        String baseAlias = getString(root, "baseAlias", null);
        String baseFilter = getString(root, "baseFilter", null);
        String fileName = getString(root, "fileName", consumerId + ".csv");
        boolean writeHeader = getBoolean(root, "writeHeader", true);
        Integer expectedCols = getInteger(root, "expectedColumnCount");
        LineSeparatorPolicy lineSep = LineSeparatorPolicy.valueOf(
                getString(root, "lineSeparator", "LF").trim().toUpperCase());
        String delimStr = getString(root, "delimiter", ",");
        if (delimStr.length() != 1) {
            throw new IllegalArgumentException("Consumer '" + consumerId + "' delimiter must be a single character");
        }
        String charset = getString(root, "charset", "UTF-8");
        boolean writeBom = getBoolean(root, "writeBom", false);
        boolean sanitizeFormula = getBoolean(root, "sanitizeFormula", false);
        ErrorPolicy errorPolicy = ErrorPolicy.valueOf(
                getString(root, "errorPolicy", "FAIL_FAST").trim().toUpperCase());
        Integer maxSkipObj = getInteger(root, "maxSkippedRows");
        int maxSkippedRows = maxSkipObj == null ? 0 : maxSkipObj;
        boolean allowCartesianExpand = getBoolean(root, "allowCartesianExpand", false);

        List<RelationSpec> localRelations = parseRelations(getListOfMaps(root, "localRelations"));
        List<ColumnSpec> rawColumns = parseColumns(getListOfMaps(root, "columns"));
        List<ColumnSpec> expandedColumns = expandIncludes(rawColumns, groups, 0);

        return new ConsumerSpec(
                consumerId, baseCategory, baseAlias, baseFilter, fileName, writeHeader,
                expectedCols, lineSep, delimStr.charAt(0), charset, writeBom, sanitizeFormula,
                errorPolicy, maxSkippedRows, allowCartesianExpand, localRelations, expandedColumns
        );
    }

    private List<ColumnSpec> expandIncludes(List<ColumnSpec> raw, FieldGroupCatalog groups, int depth) {
        if (depth > 8) {
            throw new IllegalArgumentException("Field group include depth exceeded limit (possible cycle)");
        }
        List<ColumnSpec> out = new ArrayList<>(raw.size());
        for (ColumnSpec col : raw) {
            if (col.isInclude()) {
                List<ColumnSpec> groupCols = groups.groups().get(col.include());
                if (groupCols == null) {
                    throw new IllegalArgumentException("Unknown field group in include: '" + col.include() + "'");
                }
                out.addAll(expandIncludes(groupCols, groups, depth + 1));
            } else {
                out.add(col);
            }
        }
        return out;
    }

    private List<RelationSpec> parseRelations(List<Map<String, Object>> list) {
        List<RelationSpec> out = new ArrayList<>(list.size());
        for (Map<String, Object> m : list) {
            String alias = requireString(m, "alias");
            String from = getString(m, "from", null);
            List<String> sourceKeys = getStringOrList(m, "sourceKey", "sourceKeys");
            String targetCategory = getString(m, "targetCategory", null);
            List<String> targetKeys = getStringOrList(m, "targetKey", "targetKeys");
            String fromSlot = getString(m, "fromSlot", null);
            String provider = getString(m, "provider", null);
            List<String> dependsOn = getStringList(m, "dependsOn");
            List<String> producedFields = getStringList(m, "producedFields");
            String filter = getString(m, "filter", null);
            String sortBy = getString(m, "sortBy", null);
            JoinCardinality cardinality = JoinCardinality.valueOf(
                    getString(m, "cardinality", "FIRST").trim().toUpperCase());
            OnMultiplePolicy onMultiple = OnMultiplePolicy.valueOf(
                    getString(m, "onMultiple", "FIRST").trim().toUpperCase());

            out.add(new RelationSpec(
                    alias, from, sourceKeys, targetCategory, targetKeys,
                    fromSlot, provider, dependsOn, producedFields, filter, sortBy, cardinality, onMultiple
            ));
        }
        return out;
    }

    private List<ColumnSpec> parseColumns(List<Map<String, Object>> list) {
        List<ColumnSpec> out = new ArrayList<>(list.size());
        for (Map<String, Object> m : list) {
            out.add(new ColumnSpec(
                    getString(m, "include", null),
                    getString(m, "header", null),
                    getString(m, "ref", null),
                    getString(m, "fromList", null),
                    getString(m, "filter", null),
                    getString(m, "sortBy", null),
                    getString(m, "pick", null),
                    getString(m, "agg", null),
                    getStringList(m, "coalesce"),
                    getString(m, "expr", null),
                    getString(m, "fn", null),
                    getStringList(m, "args"),
                    getStringList(m, "dependsOn"),
                    getString(m, "const", null),
                    getStringList(m, "converters"),
                    getString(m, "default", ""),
                    getBoolean(m, "blankAsNull", true)
            ));
        }
        return out;
    }

    private static String requireString(Map<String, Object> map, String key) {
        String val = getString(map, key, null);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required config field: '" + key + "'");
        }
        return val;
    }

    private static String getString(Map<String, Object> map, String key, String defaultVal) {
        Object v = map.get(key);
        return v == null ? defaultVal : v.toString();
    }

    private static Integer getInteger(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        return Integer.parseInt(v.toString().trim());
    }

    private static boolean getBoolean(Map<String, Object> map, String key, boolean defaultVal) {
        Object v = map.get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return Boolean.parseBoolean(s);
        return defaultVal;
    }

    private static List<String> getStringOrList(Map<String, Object> map, String singleKey, String listKey) {
        if (map.containsKey(listKey)) {
            return getStringList(map, listKey);
        }
        String single = getString(map, singleKey, null);
        return single == null ? Collections.emptyList() : List.of(single);
    }

    private static List<String> getStringList(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) return Collections.emptyList();
        if (v instanceof List<?> list) {
            List<String> out = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item != null) out.add(item.toString());
            }
            return out;
        }
        return List.of(v.toString());
    }

    private static List<Map<String, Object>> getListOfMaps(Map<String, Object> map, String key) {
        return asListOfMaps(map.get(key), key);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asListOfMaps(Object value, String fieldName) {
        if (value == null) return Collections.emptyList();
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected JSON array for '" + fieldName + "'");
        }
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (!(item instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException(
                        "Expected JSON object at '" + fieldName + "[" + i + "]', got: " + item);
            }
            out.add((Map<String, Object>) m);
        }
        return out;
    }
}
