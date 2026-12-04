package com.sebu.backend.labchat;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.sebu.backend.labchat.LabCatalog.Lab;

class LabTopicSearchTest {
    final LabVectorSearch vectors=mock(LabVectorSearch.class);
    final LabTopicSearch search=new LabTopicSearch(vectors);
    final Lab reference=new Lab(1,"기준","가","전산","",List.of("주행 영상"));
    final Lab description=new Lab(2,"시각","나","전산","주행 영상에서 보행자를 찾는다",List.of());
    final Lab field=new Lab(3,"로봇","다","기계","",List.of("주행 영상"));
    final Lab empty=new Lab(4,"주행 영상","라","전산","",List.of());
    @Test void descriptionAndFieldParticipateWithoutReviewsAndEmptyLabDoesNot() {
        assertThat(search.search(List.of(description,field,empty),List.of("주행 영상"),null,""))
                .extracting(Lab::id).containsExactly(2L,3L);
    }
    @Test void similarExcludesReferenceAndRespectsDepartment() {
        assertThat(search.search(List.of(reference,description,field,empty),List.of(),reference,"전산"))
                .containsExactly(description);
    }
    @Test void semanticOnlyCandidateSurvivesAndUnknownWorkerIdsDoNot() {
        when(vectors.rank(anyString(),anyList())).thenReturn(List.of(99L,2L));
        assertThat(search.search(List.of(description,empty),List.of("pedestrian detection"),null,"")).containsExactly(description);
    }
}
