package com.sebu.backend.labchat;

import java.util.List;
import java.util.Set;

/** Catalogue labels reviewed against the bilingual false negative in the recommendation audit. */
final class RegisteredFieldNames {
    private static final Set<String> FEDERATED_LEARNING = Set.of("연합학습", "federated learning");

    private RegisteredFieldNames() {}

    static Set<String> equivalents(String label) {
        String normalized = LabTopicSearch.normalize(label).replace("연합 학습", "연합학습");
        return FEDERATED_LEARNING.contains(normalized) ? FEDERATED_LEARNING : Set.of();
    }

    static Set<String> requested(List<String> terms) {
        for (int i = 0; i < terms.size(); i++) {
            var labels = equivalents(terms.get(i));
            if (labels.isEmpty() && i + 1 < terms.size())
                labels = equivalents(terms.get(i) + " " + terms.get(i + 1));
            if (!labels.isEmpty()) return labels;
        }
        return Set.of();
    }
}
