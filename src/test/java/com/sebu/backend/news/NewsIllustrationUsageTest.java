package com.sebu.backend.news;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class NewsIllustrationUsageTest {
    @Test
    void recordsReportedUsageEvenIfIllustrationValidationFails() {
        var repository = mock(NewsRepository.class);
        var claude = mock(ClaudeNewsClient.class);
        var service = new NewsService(repository, null, claude, null);
        var claim = new NewsRepository.Claim(42L, "attempt", false);
        var keywords = List.of("로봇");
        var usage = new ClaudeNewsClient.Usage("test-model", 120, 32, 14);
        when(repository.claimReanalysis(42L)).thenReturn(claim);
        when(repository.illustrationTopic(42L)).thenReturn(Optional.of(new NewsRepository.IllustrationTopic("제목", keywords)));
        when(claude.illustrate(eq("제목"), eq(keywords), any())).thenAnswer(call -> {
            call.<Consumer<ClaudeNewsClient.Usage>>getArgument(2).accept(usage);
            throw NewsFailure.invalidAnalysis();
        });
        assertThatThrownBy(() -> service.generateIllustration(42L, true)).isInstanceOf(NewsFailure.class);
        verify(repository).recordIllustrationUsage(claim, usage);
        verify(repository).releaseReanalysis(claim);
        verify(repository, never()).completeIllustration(any(), any());
    }
}
