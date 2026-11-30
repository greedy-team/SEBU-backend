package com.sebu.backend.mypage.recommendation;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.sebu.backend.laboratoryreview.domain.*;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public final class LaboratoryPreferenceModels {
    private LaboratoryPreferenceModels() {}

    public record PutRequest(
            @NotNull ResearchIntensity researchIntensity,
            @NotNull Compensation compensation,
            @NotNull Atmosphere atmosphere,
            @NotNull @Size(max = 10) List<@NotNull LaboratoryReviewTag> tags) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static PutRequest fromJson(JsonNode input) {
            if (!input.isObject()) throw new IllegalArgumentException("Invalid preference object");
            JsonNode rawTags = input.get("tags");
            List<LaboratoryReviewTag> tags = null;
            if (rawTags != null && !rawTags.isNull()) {
                if (!rawTags.isArray()) throw new IllegalArgumentException("Invalid preference tags");
                tags = new ArrayList<>(rawTags.size());
                for (JsonNode value : rawTags) tags.add(enumValue(value, LaboratoryReviewTag.class));
            }
            return new PutRequest(enumValue(input.get("researchIntensity"), ResearchIntensity.class),
                    enumValue(input.get("compensation"), Compensation.class),
                    enumValue(input.get("atmosphere"), Atmosphere.class), tags);
        }

        private static <E extends Enum<E>> E enumValue(JsonNode value, Class<E> type) {
            if (value == null || value.isNull()) return null;
            if (!value.isTextual()) throw new IllegalArgumentException("Invalid preference selection");
            return Enum.valueOf(type, value.textValue());
        }

        public Selection selection() {
            return new Selection(researchIntensity, compensation, atmosphere, tags);
        }
    }

    public record Selection(ResearchIntensity researchIntensity, Compensation compensation,
                            Atmosphere atmosphere, List<LaboratoryReviewTag> tags) {
        public Selection {
            Objects.requireNonNull(researchIntensity);
            Objects.requireNonNull(compensation);
            Objects.requireNonNull(atmosphere);
            Objects.requireNonNull(tags);
            if (tags.size() > 10 || tags.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("INVALID_PREFERENCE_TAGS");
            }
            tags = tags.stream().distinct().sorted(Comparator.comparing(LaboratoryReviewTag::name)).toList();
        }
    }

    public record Preference(long version, ResearchIntensity researchIntensity,
                             Compensation compensation, Atmosphere atmosphere,
                             List<LaboratoryReviewTag> tags, OffsetDateTime updatedAt) {
        public Preference { tags = List.copyOf(tags); }
        public Selection selection() {
            return new Selection(researchIntensity, compensation, atmosphere, tags);
        }
    }
    public record PutResponse(Preference preference) {}
}
