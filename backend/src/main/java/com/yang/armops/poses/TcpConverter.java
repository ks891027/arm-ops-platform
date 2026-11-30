package com.yang.armops.poses;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.gateway.TcpPose;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores a TcpPose as JSON: {"xyz": [m], "rpy": [rad]}. */
@Converter
public class TcpConverter implements AttributeConverter<TcpPose, String> {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String convertToDatabaseColumn(TcpPose tcp) {
        try {
            return tcp == null ? null : MAPPER.writeValueAsString(tcp);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Override
    public TcpPose convertToEntityAttribute(String json) {
        try {
            return json == null ? null : MAPPER.readValue(json, TcpPose.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
