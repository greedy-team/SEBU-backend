package com.sebu.backend.labchat;

import com.sebu.backend.mypage.recommendation.ChatReviewEvidence;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.sebu.backend.labchat.LabChatModels.*;
import static com.sebu.backend.labchat.LabCatalog.Lab;

class LabChatEngineTest {
    private static EvidenceAudit completeAudit(List<Proof> proofs) {
        return new EvidenceAudit(proofs,List.of());
    }

    static final String COMBINED = "디지털 건축도면을 등록했고 공개 후기에 지도 피드백이 활발했다고 적힌 곳만 원해.";
    final Lab registered=new Lab(2,"건축","이","건축","",List.of("디지털 건축도면"));
    final ChatReviewEvidence.Facts feedback=new ChatReviewEvidence.Facts(Map.of("ACTIVE_FEEDBACK",1L),1,List.of());

    private void feedbackOnlyPlan() {
        setup(new Plan(Scope.ENVIRONMENT,List.of(),"",0,"","디지털 건축도면 등록, 활발한 지도 피드백",
                List.of("ACTIVE_FEEDBACK"),true,"",List.of()));
        when(db.current()).thenReturn(Map.of(1L,lab,2L,registered));
        when(reviews.candidates(9,true)).thenReturn(List.of(1L,2L));
    }

    @Test void blocksQuestion23WhenOnlySeparateLabsHaveTheTwoFacts() {
        feedbackOnlyPlan();
        when(reviews.load(any())).thenReturn(Map.of(1L,feedback));
        var result=engine.ask(9,origin,State.empty(),COMBINED);
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.matches()).isEmpty();
        verify(claude,never()).call(eq("answer"),any(),any());
    }

    @Test void acceptsBothFactsOnOneLabAndRechecksItsRegisteredField() {
        feedbackOnlyPlan();
        when(reviews.load(any())).thenReturn(Map.of(1L,feedback,2L,feedback));
        decide(2,"2-r");
        var result=engine.ask(9,origin,State.empty(),COMBINED);
        assertThat(result.matches()).extracting(Match::laboratoryId).containsExactly(2L);
        assertThat(result.sources()).extracting(Source::ref).containsExactlyInAnyOrder("2-r","2-f");
        when(db.current()).thenReturn(Map.of(2L,new Lab(2,registered.name(),"이","건축","",List.of())));
        assertThatThrownBy(()->engine.verify(origin,result)).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
    }

    @Test void missingOriginalRequirementBlocksEvenWhenPlanHasNoCriteria() {
        feedbackOnlyPlan();
        when(reviews.load(any())).thenReturn(Map.of(1L,feedback));
        decide(1,"1-r");
        when(claude.call(eq("audit"),any(),eq(EvidenceAudit.class))).thenReturn(
                new EvidenceAudit(List.of(),List.of("학회 참가 후기도 필수")));
        var result=engine.ask(9,origin,State.empty(),"지도 피드백과 학회 참가 후기도 모두 필수야.");
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.matches()).isEmpty();
        assertThat(result.sources()).isEmpty();
    }

    @Test void alternativesDoNotActivateTheMandatoryRegistrationGate() {
        feedbackOnlyPlan();
        when(reviews.load(any())).thenReturn(Map.of(1L,feedback));
        decide(1,"1-r");
        var result=engine.ask(9,origin,State.empty(),"디지털 건축도면을 등록했거나 활발한 피드백 후기가 있으면 돼.");
        assertThat(result.matches()).extracting(Match::laboratoryId).containsExactly(1L);
    }
    final LabCatalog db=mock(LabCatalog.class);
    final LabTopicSearch search=mock(LabTopicSearch.class);
    final ChatReviewEvidence reviews=mock(ChatReviewEvidence.class);
    final ChatClaude claude=mock(ChatClaude.class);
    final LabChatEngine engine=new LabChatEngine(db,search,reviews,claude,false,true);
    final Origin origin=new Origin(Entry.SEARCH,null,null);
    final Lab lab=new Lab(1,"영상","박","정보","보행자 인식",List.of());
    final Plan plan=new Plan(Scope.TOPIC,List.of("보행자"),"",0,"","",List.of(),false,"",List.of(new Criterion(EvidenceKind.RESEARCH,"보행자 인식",List.of())));
    void setup(Plan p) {
        when(db.current()).thenReturn(Map.of(1L,lab));
        when(claude.call(eq("audit"),any(),eq(EvidenceAudit.class))).thenReturn(completeAudit(List.of(new Proof(1,0,"1-d","보행자 인식"))));
        when(claude.call(eq("plan"),any(),eq(Plan.class))).thenReturn(p);
        when(search.search(any(),any(),any(),any())).thenReturn(List.of(lab));
    }
    void decide(long id,String ref) {
        when(claude.call(eq("answer"),any(),eq(Decision.class))).thenReturn(new Decision(Status.ANSWERED,
                List.of(new Choice(id,"소개에 보행자 인식이 있어요.",List.of(ref))),""));
    }
    @Test void noReviewNeededAndModifiedDescriptionInvalidatesCitedAnswer() {
        setup(plan);decide(1,"1-d");
        var result=engine.ask(9,origin,State.empty(),"보행자 연구는?");
        engine.verify(origin,result);
        verifyNoInteractions(reviews);
        when(db.current()).thenReturn(Map.of(1L,new Lab(1,"영상","박","정보","다른 분야",List.of())));
        assertThatThrownBy(()->engine.verify(origin,result)).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
    }
    @Test void rejectsInventedIdForeignCitationOrOnlyMetadata() {
        setup(plan);
        for(var c:List.of(new Choice(99,"",List.of("1-d")),new Choice(1,"",List.of("2-d")),new Choice(1,"",List.of("1-i")))) {
            decide(c.laboratoryId(),c.evidenceRefs().getFirst());
            assertThatThrownBy(()->engine.ask(9,origin,State.empty(),"보행자")).hasFieldOrPropertyWithValue("code","CHAT_INVALID_ANSWER");
        }
    }
    @Test void mandatoryReviewConditionAbsentAbstainsBeforeAnswerCall() {
        setup(new Plan(Scope.TOPIC,List.of("보행자"),"",0,"","학업 병행 필수",List.of("STUDY_RESEARCH_BALANCE"),true,"",List.of(new Criterion(EvidenceKind.RESEARCH,"보행자 인식",List.of()))));
        assertThat(engine.ask(9,origin,State.empty(),"학업 병행 필수").status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        verify(claude,never()).call(eq("answer"),any(),any());
    }
    @Test void mriRestorationRejectsAnAuditedRetinaCardAndKeepsTheMriCard() {
        String question = "MRI 영상 복원을 연구하는 연구실을 추천해 줘.";
        var retina = new Lab(71001, "망막 영상 AI 연구실", "김", "전산",
                "망막 사진에서 당뇨성 망막병증 징후를 분류하는 딥러닝을 연구한다.", List.of("의료 영상 기반 딥러닝"));
        var mri = new Lab(71002, "MRI 복원 연구실", "박", "전산",
                "잡음이 섞인 MRI 영상을 딥러닝으로 복원한다.", List.of("딥러닝"));
        var criterion = new Criterion(EvidenceKind.RESEARCH, "MRI 영상 복원", List.of("MRI reconstruction"));
        setup(new Plan(Scope.TOPIC, List.of("MRI", "의료 영상"), "", 0, "", "", List.of(),
                false, "", List.of(criterion)));
        when(db.current()).thenReturn(Map.of(retina.id(), retina, mri.id(), mri));
        when(search.search(any(), any(), any(), any())).thenReturn(List.of(mri, retina));
        when(claude.call(eq("answer"), any(), eq(Decision.class))).thenReturn(new Decision(Status.ANSWERED,
                List.of(new Choice(mri.id(), "MRI 영상을 복원합니다.", List.of("71002-d")),
                        new Choice(retina.id(), "영상 분석을 연구합니다.", List.of("71001-d", "71001-f"))), ""));
        when(claude.call(eq("audit"), any(), eq(EvidenceAudit.class))).thenReturn(completeAudit(List.of(
                new Proof(mri.id(), 0, "71002-d", mri.description()),
                new Proof(retina.id(), 0, "71001-f", retina.fields().getFirst()),
                new Proof(retina.id(), 0, "71001-d", retina.description()))));
        var result = engine.ask(9, origin, State.empty(), question);
        assertThat(result.matches()).extracting(Match::laboratoryId).containsExactly(mri.id());
        assertThat(result.sources()).extracting(Source::laboratoryId).containsOnly(mri.id());
        assertThat(result.state().lastIds()).containsExactly(mri.id());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "MRI 영상 복원, 자기공명영상의 재구성을 연구한다., true",
            "MRI 영상 복원, Reconstruction of magnetic resonance images, true",
            "MRI 영상 복원, MRI 영상을 분류한다., false",
            "MRI 영상 복원, 망막 영상을 복원한다., false",
            "MRI 영상 복원, MRI 영상을 분류한다. 다른 연구에서는 망막 영상을 복원한다., false",
            "의료 영상 분류, 망막 영상을 분류한다., true",
            "MRI 복원 또는 망막 분류, 망막 영상을 분류한다., true"
    })
    void checksBothPartsOfTheTaskWithoutNarrowingOtherRequests(String condition, String quote, boolean expected) {
        var criterion = new Criterion(EvidenceKind.RESEARCH, condition, List.of());
        var plan = new Plan(Scope.TOPIC, List.of(), "", 0, "", "", List.of(), false, "", List.of(criterion));
        var source = new Source("1-d", "LAB_DESCRIPTION", 1L, quote);
        when(claude.call(eq("audit"), any(), eq(EvidenceAudit.class))).thenReturn(
                completeAudit(List.of(new Proof(1L, 0, "1-d", quote))));
        var verified = RequiredEvidence.verify(claude, condition, plan, "", Map.of(1L, List.of(source)),
                Map.of(), List.of());
        assertThat(verified.containsKey(1L)).isEqualTo(expected);
    }

    @Test void fieldsOnlyReasonsUseExactRegisteredLabelsAndDropInventedMedicalGoals() {
        assertThat(LabChatEngine.registeredFieldReason(List.of("영상 분석","의료 영상"),List.of("의료 영상"),"없는 질병 진단",null))
                .contains("‘의료 영상’").doesNotContain("진단");
        assertThatThrownBy(()->LabChatEngine.registeredFieldReason(List.of(),List.of(),"",null))
                .hasFieldOrPropertyWithValue("code","CHAT_INVALID_ANSWER");
    }
    @Test void ambiguousReferenceAsksForClarification() {
        setup(new Plan(Scope.SIMILAR,List.of(),"",0,"","",List.of(),false,"",List.of()));
        assertThat(engine.ask(9,origin,new State(plan,List.of(1L,2L)),"거기랑 비슷한 곳").status()).isEqualTo(Status.CLARIFY);
    }
    @Test void unavailableFactNeedsNeitherCandidateSearchNorFollowupQuestion() {
        setup(new Plan(Scope.UNAVAILABLE_FACT,List.of(),"",0,"","",List.of(),false,"",List.of()));
        var result=engine.ask(9,new Origin(Entry.SEARCH,null,1L),new State(plan,List.of(1L)),"이번 방학에 몇 명을 뽑나요?");
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.clarification()).contains("확인할 수 없어요").doesNotContain("?");
        assertThat(result.state().lastIds()).containsExactly(1L);
        assertThat(result.matches()).isEmpty();
        verifyNoInteractions(search,reviews);
        verify(claude,never()).call(eq("answer"),any(),any());
    }
    @Test void partialMatchIsAbsentFromAnswerSourcesAndFollowingTurn() {
        var other=new Lab(2,"일반 영상","김","정보","영상 인식",List.of());
        setup(plan);
        when(db.current()).thenReturn(Map.of(1L,lab,2L,other));
        when(search.search(any(),any(),any(),any())).thenReturn(List.of(lab,other));
        when(claude.call(eq("answer"),any(),eq(Decision.class))).thenReturn(new Decision(Status.ANSWERED,List.of(
                new Choice(2,"영상",List.of("2-d")),new Choice(1,"보행자",List.of("1-d"))),"두 곳을 비교하세요."));
        when(claude.call(eq("audit"),any(),eq(EvidenceAudit.class))).thenReturn(completeAudit(List.of(
                new Proof(2,0,"1-d","보행자 인식"),new Proof(2,0,"2-d","없는 문구"),new Proof(1,0,"1-d","보행자 인식"))));
        var result=engine.ask(9,origin,State.empty(),"보행자 인식");
        assertThat(result.state().lastIds()).containsExactly(1L);
        assertThat(result.matches()).extracting(Match::laboratoryId).containsExactly(1L);
        assertThat(result.sources()).extracting(Source::laboratoryId).containsOnly(1L);
        assertThat(result.clarification()).isEmpty();
    }
    @Test void fieldListNeedsOneDirectConceptOrItsEquivalent() {
        var condition=new Criterion(EvidenceKind.RESEARCH,"공급망 관리",List.of("supply chain management"));
        var broad=new Source("1-f","RESEARCH_FIELD",1,"구매 관리, 공급망 위험");
        var exact=new Source("2-f","RESEARCH_FIELD",2,"supply chain management");
        when(claude.call(eq("audit"),any(),eq(EvidenceAudit.class))).thenReturn(completeAudit(List.of(
                new Proof(1,0,"1-f",broad.excerpt()),new Proof(2,0,"2-f",exact.excerpt()))));
        assertThat(RequiredEvidence.verify(claude,"공급망 관리",new Plan(Scope.TOPIC,List.of(),"",0,"","",List.of(),false,"",List.of(condition)),"",Map.of(1L,List.of(broad),2L,List.of(exact)),
                Map.of(1L,List.of("구매 관리","공급망 위험"),2L,List.of("supply chain management")), List.of()))
                .containsOnlyKeys(2L);
    }
    @Test void missingOneOfTwoCriteriaAbstains() {
        setup(new Plan(Scope.TOPIC,List.of("보행자"),"",0,"","",List.of(),false,"",List.of(
                new Criterion(EvidenceKind.RESEARCH,"보행자 인식",List.of()),new Criterion(EvidenceKind.RESEARCH,"야간 촬영",List.of()))));
        decide(1,"1-d");
        var result=engine.ask(9,origin,State.empty(),"야간 촬영과 보행자 인식이 모두 필요해");
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.matches()).isEmpty();
    }

    @Test void groupedQuoteCanProveOneExactStoredFieldButCannotCombineFragments() {
        var fields = List.of("ETF", "자산가격결정", "투자자심리", "행동재무");
        var fieldSource = new Source("480-f", "RESEARCH_FIELD", 480L, String.join(", ", fields));
        String groupedQuote = "투자자심리, 행동재무";
        for (String condition : List.of("행동재무", "투자자 심리", "투자자 행동재무")) {
            var criterion = new Criterion(EvidenceKind.RESEARCH, condition, List.of());
            var fieldPlan = new Plan(Scope.TOPIC, List.of(condition), "", 0, "", "", List.of(), false, "", List.of(criterion));
            when(claude.call(eq("audit"), any(), eq(EvidenceAudit.class))).thenReturn(
                    completeAudit(List.of(new Proof(480, 0, "480-f", groupedQuote))));
            var result = RequiredEvidence.verify(claude, condition, fieldPlan, "", Map.of(480L, List.of(fieldSource)),
                    Map.of(480L, fields), List.of());
            assertThat(result.containsKey(480L)).isEqualTo(!condition.equals("투자자 행동재무"));
        }
    }

    @Test void blankAuditEntriesDoNotDiscardTwoProvenFields() {
        assertTwoFieldAudit(320L, "건축 정보 모델링 (BIM)", "디지털 건축도면", List.of(""), Status.ANSWERED);
        assertTwoFieldAudit(480L, "행동재무", "투자자심리", List.of("  "), Status.ANSWERED);
    }

    @Test void nonblankMissingConditionStillBlocksEvenWithTwoProvenFields() {
        assertTwoFieldAudit(480L, "행동재무", "투자자심리", List.of("", "지도 피드백"), Status.INSUFFICIENT_EVIDENCE);
    }

    private void assertTwoFieldAudit(long id, String first, String second, List<String> missing, Status expected) {
        var target = new Lab(id, "연구실", "교수", "학과", "", List.of(first, second));
        var criteria = List.of(new Criterion(EvidenceKind.RESEARCH, first, List.of()),
                new Criterion(EvidenceKind.RESEARCH, second, List.of()));
        setup(new Plan(Scope.TOPIC, List.of(first, second), "", 0, "", "", List.of(), false, "", criteria));
        when(db.current()).thenReturn(Map.of(id, target));
        when(search.search(any(), any(), any(), any())).thenReturn(List.of(target));
        String ref = id + "-f";
        decide(id, ref);
        when(claude.call(eq("audit"), any(), eq(EvidenceAudit.class))).thenReturn(new EvidenceAudit(
                List.of(new Proof(id, 0, ref, first), new Proof(id, 1, ref, second)), missing));
        var result = engine.ask(9, origin, State.empty(), first + "과 " + second + "를 모두 명시한 연구실");
        assertThat(result.status()).isEqualTo(expected);
        assertThat(result.state().lastIds()).isEqualTo(expected == Status.ANSWERED ? List.of(id) : List.of());
    }
    @Test void broaderPlannerSynonymCannotCompeteWithExplicitCatalogTerm() {
        var labs=Map.of(1L,new Lab(1,"A","A","A","",List.of("소음 제어 (noise control)")),
                2L,new Lab(2,"B","B","B","",List.of("음향학")),
                3L,new Lab(3,"C","C","C","",List.of("noise control")));
        var choices=List.of(new Match(1,"A","",List.of("1-f")),new Match(2,"B","",List.of("2-f")),new Match(3,"C","",List.of("3-f")));
        var criterion=new Criterion(EvidenceKind.RESEARCH,"소음제어",List.of("음향학","noise control"));
        assertThat(RequiredEvidence.directFieldMatches(choices,List.of(criterion),labs))
                .extracting(Match::laboratoryId).containsExactly(1L,3L);
    }
    @Test void environmentQueryReturnsThreeCitedLabsWithoutResearchTopicOrDepartment() {
        var labs=Map.of(1L,lab,2L,new Lab(2,"다른 환경","최","정보","",List.of()),
                3L,new Lab(3,"병행 환경","김","정보","",List.of()));
        var p=new Plan(Scope.ENVIRONMENT,List.of(),"",0,"","학업·연구 병행",
                List.of("STUDY_RESEARCH_BALANCE"),true,"",List.of());
        setup(p);
        when(db.current()).thenReturn(labs);
        when(reviews.candidates(9,true)).thenReturn(List.of(1L,2L,3L));
        var facts=new ChatReviewEvidence.Facts(Map.of("STUDY_RESEARCH_BALANCE",1L),2,List.of());
        when(reviews.load(any())).thenReturn(Map.of(1L,facts,2L,facts,3L,facts));
        when(claude.call(eq("answer"),any(),eq(Decision.class))).thenReturn(new Decision(Status.ANSWERED,
                List.of(new Choice(1,"병행 후기가 있어요.",List.of("1-r")),
                        new Choice(2,"병행 후기가 있어요.",List.of("2-r")),
                        new Choice(3,"병행 후기가 있어요.",List.of("3-r"))),""));
        var result=engine.ask(9,origin,State.empty(),"학업과 연구를 병행할 수 있다는 후기가 있는 연구실 세 곳");
        assertThat(result.matches()).hasSize(3);
        assertThat(result.sources()).allMatch(s->s.kind().equals("REVIEW_COUNTS"));
        verifyNoInteractions(search);
    }
    @Test void separateRegisteredTranslationsSurviveWithoutAcceptingBroaderOrAmbiguousLabels() {
        var labs=new LinkedHashMap<Long,Lab>();
        for(String label:List.of("연합학습","Federated Learning","분산학습","FL","Distributed Learning")) {
            long id=labs.size()+1L;
            labs.put(id,new Lab(id,label,"교수","전산","",List.of(label)));
        }
        var choices=labs.values().stream().map(l->new Match(l.id(),l.name(),"",List.of(l.id()+"-f"))).toList();
        for(String key:List.of("연합 학습","federated learning")) {
            var criterion=new Criterion(EvidenceKind.RESEARCH,key,List.of("분산학습","FL","Distributed Learning"));
            assertThat(RequiredEvidence.directFieldMatches(choices,List.of(criterion),labs))
                    .extracting(Match::laboratoryId).containsExactly(1L,2L);
        }
        assertThat(RequiredEvidence.directFieldMatches(choices.subList(1,choices.size()),
                List.of(new Criterion(EvidenceKind.RESEARCH,"연합학습",List.of("분산학습"))),labs))
                .extracting(Match::laboratoryId).containsExactly(2L);
    }
    @Test void similarCanCiteBothLabsAndRechecksTheReferenceIfItChanges() {
        var anchor=new Lab(2,"기준","최","정보","주행 영상",List.of("영상 분석"));
        setup(new Plan(Scope.SIMILAR,List.of("보행자"),"",1,"","",List.of(),false,"",List.of()));
        when(db.current()).thenReturn(Map.of(1L,lab,2L,anchor));
        when(claude.call(eq("answer"),any(),eq(Decision.class))).thenReturn(new Decision(Status.ANSWERED,
                List.of(new Choice(1,"영상 인식을 다룹니다.",List.of("1-d","2-f"))),""));
        var result=engine.ask(9,origin,new State(plan,List.of(2L)),"첫 번째와 유사한 다른 곳");
        assertThat(result.matches()).extracting(Match::laboratoryId).containsExactly(1L);
        engine.verify(origin,result);
        when(db.current()).thenReturn(Map.of(1L,lab));
        when(claude.call(eq("audit"),any(),eq(EvidenceAudit.class))).thenReturn(completeAudit(List.of(new Proof(1,0,"1-d","보행자 인식"))));
        assertThatThrownBy(()->engine.verify(origin,result)).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
    }
    @Test void newsMustHavePublicArticleFieldForThisLab() {
        setup(plan);
        assertThatThrownBy(()->engine.ask(9,new Origin(Entry.NEWS,3L,1L),State.empty(),"연결점")).hasFieldOrPropertyWithValue("code","CHAT_NOT_FOUND");
        verifyNoInteractions(claude);
    }
}
