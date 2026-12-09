package com.demo.xmlconsumer.xml;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming StAX XML parser that reads a formatted 3-level XML document into:
 * {@code Map<String, List<Map<String, Object>>>}.
 *
 * <p>Expected XML structure:</p>
 * <pre>{@code
 * <Dataset>
 *   <Category name="ClassA">
 *     <Module>
 *       <a1>A001</a1>
 *       <bizType>NORMAL</bizType>
 *     </Module>
 *   </Category>
 * </Dataset>
 * }</pre>
 *
 * <p>Interns attribute key names via a local key pool to significantly reduce JVM heap footprint
 * on 20MB+ XML files.</p>
 */
public final class StaxXmlStructuredParser {

    private final XMLInputFactory factory;

    public StaxXmlStructuredParser() {
        this.factory = XMLInputFactory.newInstance();
        this.factory.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        this.factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        this.factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
    }

    public Map<String, List<Map<String, Object>>> parse(Path xmlFile) throws IOException, XMLStreamException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(xmlFile), 64 * 1024)) {
            return parse(in);
        }
    }

    public Map<String, List<Map<String, Object>>> parse(InputStream in) throws XMLStreamException {
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        // Local string pool to deduplicate repeated attribute keys without polluting JVM StringTable
        Map<String, String> keyPool = new HashMap<>(256);

        XMLStreamReader reader = factory.createXMLStreamReader(in, "UTF-8");
        try {
            int depth = 0;
            String currentCategory = null;
            List<Map<String, Object>> currentList = null;
            Map<String, Object> currentModule = null;
            String currentAttr = null;
            StringBuilder textBuf = new StringBuilder(64);

            while (reader.hasNext()) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        depth++;
                        String localName = reader.getLocalName();
                        if (depth == 2) {
                            // <Category name="ClassA"> or <ClassA>
                            String attrName = reader.getAttributeValue(null, "name");
                            currentCategory = (attrName != null && !attrName.isEmpty()) ? attrName : localName;
                            currentCategory = keyPool.computeIfAbsent(currentCategory, k -> k);
                            currentList = result.computeIfAbsent(currentCategory, k -> new ArrayList<>());
                        } else if (depth == 3) {
                            currentModule = new HashMap<>(16);
                            // Also capture XML attributes on <Module .../> if present
                            int attrCount = reader.getAttributeCount();
                            for (int i = 0; i < attrCount; i++) {
                                String k = keyPool.computeIfAbsent(reader.getAttributeLocalName(i), s -> s);
                                currentModule.put(k, reader.getAttributeValue(i));
                            }
                        } else if (depth == 4) {
                            currentAttr = keyPool.computeIfAbsent(localName, k -> k);
                            textBuf.setLength(0);
                        }
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (depth == 4 && currentAttr != null) {
                            textBuf.append(reader.getText());
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (depth == 4 && currentModule != null && currentAttr != null) {
                            currentModule.put(currentAttr, textBuf.toString());
                            currentAttr = null;
                        } else if (depth == 3 && currentList != null && currentModule != null) {
                            currentList.add(currentModule);
                            currentModule = null;
                        } else if (depth == 2) {
                            currentCategory = null;
                            currentList = null;
                        }
                        depth--;
                    }
                    default -> {
                        // ignore comments, processing instructions, etc.
                    }
                }
            }
        } finally {
            reader.close();
        }
        return result;
    }
}
