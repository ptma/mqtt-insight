package com.mqttinsight.codec.impl;

import com.mqttinsight.codec.DynamicCodecSupport;
import com.mqttinsight.codec.bt.BinaryTemplate;
import com.mqttinsight.codec.proto.MappingField;
import com.mqttinsight.exception.CodecException;
import com.mqttinsight.exception.SchemaLoadException;
import com.mqttinsight.util.TopicUtil;
import com.mqttinsight.util.Utils;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decode payloads using a 010 Editor binary template ({@code .bt} file).
 * <p>The template defines the payload layout, the decoded fields are rendered as JSON through
 * {@link Utils.JSON}. Encoding is not supported because a template describes reading only.</p>
 *
 * @author ptma
 */
@Slf4j
public class BinaryTemplateCodecSupport extends JsonCodecSupport implements DynamicCodecSupport {

    private final static String[] SCHEMA_FILE_EXTENSIONS = new String[]{"bt"};

    private final static List<MappingField> MAPPING_FIELDS = List.of(
        MappingField.of("topic", "MappingFieldTopic", 50),
        MappingField.of("envVariable", "EnvironmentVariable", 30),
        MappingField.of("envValue", "EnvironmentVariableValue", 20)
    );

    private final String name;
    private final boolean instantiated;
    private final List<Map<String, String>> mappings;
    private String templateFile;
    private BinaryTemplate template;

    public BinaryTemplateCodecSupport() {
        this.name = "Binary Template";
        this.mappings = Collections.emptyList();
        this.instantiated = false;
    }

    BinaryTemplateCodecSupport(String name, String templateFile, List<Map<String, String>> mappings) throws SchemaLoadException {
        this.name = name;
        this.templateFile = templateFile;
        this.mappings = mappings;
        try {
            this.template = BinaryTemplate.load(templateFile);
            this.instantiated = true;
        } catch (Exception e) {
            throw new SchemaLoadException(e.getMessage(), e);
        }
    }

    @Override
    public DynamicCodecSupport newDynamicInstance(String name, String schemaFile, List<Map<String, String>> mappings) throws SchemaLoadException {
        return new BinaryTemplateCodecSupport(name, schemaFile, mappings);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean isInstantiated() {
        return instantiated;
    }

    @Override
    public String getSchemaFile() {
        return templateFile;
    }

    @Override
    public String[] getSchemaFileExtensions() {
        return SCHEMA_FILE_EXTENSIONS;
    }

    @Override
    public boolean mappable() {
        return true;
    }

    @Override
    public List<MappingField> getMappings() {
        return MAPPING_FIELDS;
    }

    @Override
    public boolean encodable() {
        return false;
    }

    @Override
    public String toString(String topic, byte[] payload) {
        try {
            Map<String, String> environment = new HashMap<>();
            if (mappings != null && !mappings.isEmpty()) {
                mappings.stream().filter(map -> TopicUtil.match(map.get("topic"), topic))
                    .findFirst()
                    .ifPresent(map -> {
                        environment.put(map.get("envVariable"), map.get("envValue"));
                    });
            }
            Map<String, Object> decoded = template.decode(payload, environment);
            return Utils.JSON.toString(decoded);
        } catch (Exception e) {
            log.error("Failed to decode payload with template '{}': {}", templateFile, e.getMessage());
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    /**
     * Decode a payload into a nested map following the template structure.
     * <p>Nested structs become {@code Map<String, Object>}, arrays become {@code List}
     * and {@code char[]} members become readable text up to the first null byte.</p>
     */
    public Map<String, Object> decode(byte[] payload) {
        return template.decode(payload);
    }

    @Override
    public byte[] toPayload(String topic, String text) throws CodecException {
        throw new UnsupportedOperationException("Encoding is not supported by the binary template codec.");
    }
}
