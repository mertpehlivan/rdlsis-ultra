package net.rdlultra.shared.json;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import net.rdlultra.shared.domain.LocalizedText;
import tools.jackson.core.type.TypeReference;

import java.util.Map;

/**
 * Persists {@link LocalizedText} as a jsonb object {"tr":..,"en":..,"az":..}.
 * Mapped columns declare {@code @ColumnTransformer(write = "?::jsonb")}.
 */
@Converter(autoApply = true)
public class LocalizedTextConverter implements AttributeConverter<LocalizedText, String> {

    private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {
    };

    @Override
    public String convertToDatabaseColumn(LocalizedText attribute) {
        return attribute == null ? null : Json.write(attribute.toMap());
    }

    @Override
    public LocalizedText convertToEntityAttribute(String dbData) {
        return dbData == null ? null : LocalizedText.fromMap(Json.read(dbData, MAP));
    }
}
