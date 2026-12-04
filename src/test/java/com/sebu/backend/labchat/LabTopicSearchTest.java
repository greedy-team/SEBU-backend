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
    @Test void explicitSimilarityUsesOnlyTheNamedFieldForPlanningAndRetrieval() {
        var finance=new Lab(8,"연구실","가","경제","무역 환율",List.of("국제금융","국제경제","무역","외환"));
        var focus=LabTopicSearch.referenceForQuestion(finance,"이 카드와 같은 국제금융 분야로 다른 후보도 보여줘.");
        assertThat(focus.id()).isEqualTo(finance.id());
        assertThat(focus.fields()).containsExactly("국제금융");
        assertThat(focus.description()).isEmpty();
        assertThat(LabTopicSearch.referenceForQuestion(finance,"국제금융 말고 다른 분야는?")).isSameAs(finance);
        assertThat(LabTopicSearch.referenceForQuestion(finance,"국제금융과 무역이 모두 같은 곳은?")).isSameAs(finance);
        assertThat(LabTopicSearch.referenceForQuestion(finance,"이곳과 비슷한 곳은?")).isSameAs(finance);
    }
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
    @Test void translatedRegisteredFieldRemainsRetrievableWhenSemanticSearchMisses() {
        var english=new Lab(7,"A","교수","전산","",List.of("Federated Learning"));
        var korean=new Lab(8,"B","교수","전산","",List.of("연합학습"));
        var broader=new Lab(9,"C","교수","전산","",List.of("분산학습"));
        var labs=List.of(english,korean,broader);
        assertThat(search.search(labs,List.of("연합학습"),korean,"")).containsExactly(english);
        assertThat(search.search(labs,List.of("Federated","Learning"),english,"")).containsExactly(korean);
        assertThat(search.search(labs,List.of("FL"),null,"")).isEmpty();
    }
}
