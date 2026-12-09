package com.demo.xmlconsumer.config;

import com.demo.xmlconsumer.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumer.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumer.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumer.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumer.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumer.config.ConfigModels.RelationSpec;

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
 * Loads declarative JSON configurations for the global relation graph, reusable field groups,
 * and individual consumer projections.
 */
public final class ConfigLoader {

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
            groups.put(entry.getKey(), parseColumns(asListOfMaps(entry.getValue())));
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
        List<RelationSpec> localRelations = parseRelations(getListOfMaps(root, "localRelations"));

        List<ColumnSpec> rawColumns = parseColumns(getListOfMaps(root, "columns"));
        List<ColumnSpec> expandedColumns = expandIncludes(rawColumns, groups, 0);

        return new ConsumerSpec(
                consumerId, baseCategory, baseAlias, baseFilter,
                fileName, writeHeader, localRelations, expandedColumns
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
                    throw new IllegalArgumentException("Unknown field group in include: " + col.include());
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
            String filter = getString(m, "filter", null);
            String sortBy = getString(m, "sortBy", null);
            String cardStr = getString(m, "cardinality", "FIRST");
            JoinCardinality cardinality = JoinCardinality.valueOf(cardStr.toUpperCase());

            out.add(new RelationSpec(
                    alias, from, sourceKeys, targetCategory, targetKeys,
                    fromSlot, provider, dependsOn, filter, sortBy, cardinality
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
                    getString(m, "default", "")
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
        return asListOfMaps(map.get(key));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asListOfMaps(Object value) {
        if (value == null) return Collections.emptyList();
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected JSON array");
        }
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }
}
