package com.sebu.backend.labchat;

import com.sebu.backend.mypage.recommendation.ChatReviewEvidence;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.sebu.backend.labchat.LabChatModels.*;
import static com.sebu.backend.labchat.LabCatalog.Lab;

@Service
@Profile("ai-local")
class LabChatEngine {
    private final LabCatalog catalog;
    private final LabTopicSearch search;
    private final ChatReviewEvidence reviews;
    private final ChatClaude claude;
    private final boolean preview;
    private final boolean newsEnabled;
    LabChatEngine(LabCatalog catalog, LabTopicSearch search, ChatReviewEvidence reviews, ChatClaude claude,
                  @Value("${app.news.preview-enabled:false}") boolean preview,
                  @Value("${app.news.enabled:false}") boolean newsEnabled) {
        this.catalog=catalog; this.search=search; this.reviews=reviews; this.claude=claude; this.preview=preview; this.newsEnabled=newsEnabled;
    }
    record Result(State state, Status status, List<Match> matches, List<Source> sources, String clarification) {}
    private record Candidate(long laboratoryId,String name,List<String> registeredFields,List<Source> sources) {}
    private Result empty(State state, Status status, String clarification) {
        return new Result(state,status,List.of(),List.of(),clarification);
    }
    Result ask(long user, Origin origin, State previous, String question) {
        Map<Long,Lab> labs=catalog.current();
        Lab opened=origin.laboratoryId()==null?null:labs.get(origin.laboratoryId());
        if(origin.laboratoryId()!=null && opened==null) throw ChatFailure.missing();
        List<Source> article=articleEvidence(origin);
        var input=new LinkedHashMap<String,Object>();
        input.put("question",question); input.put("entry",origin.entry());
        if(opened!=null) input.put("openedLab",Map.of("name",opened.name(),"fields",LabTopicSearch.referenceForQuestion(opened,question).fields()));
        if(!article.isEmpty()) input.put("articleContext",article.getFirst().excerpt());
        if(previous.plan()!=null) input.put("previousPlan",previous.plan());
        input.put("previousCandidates",previous.lastIds().stream().map(labs::get).filter(Objects::nonNull).map(Lab::name).toList());
        if(origin.entry()==Entry.MYPAGE) input.put("savedPreference",reviews.preference(user));
        Plan p=opened!=null && previous.plan()==null && origin.entry()==Entry.NEWS &&
                question.equals("이 기사와 이 연구실은 어떤 연구 분야가 겹쳐?")
                ? new Plan(Scope.CURRENT,List.of(),"",0,"","기사와 연구실의 연결 분야",List.of(),false,"",List.of())
                : claude.call("plan",input,Plan.class);
        if(p==null || p.scope()==null || p.terms()==null || p.requiredRatings()==null || p.conditions()==null
                || p.referenceName()==null || p.department()==null || p.terms().size()>24) throw ChatFailure.invalid();
        if(p.requiredCriteria()==null || p.requiredCriteria().size()>12 || p.requiredCriteria().stream()
                .anyMatch(c->c==null || c.kind()==null || c.condition()==null || c.condition().isBlank()
                        || c.equivalents()==null || c.equivalents().size()>12
                        || c.equivalents().stream().anyMatch(s->s==null || s.isBlank()))) throw ChatFailure.invalid();
        State pending=new State(p,previous.lastIds());
        if(p.scope()==Scope.UNAVAILABLE_FACT)
            return empty(pending,Status.INSUFFICIENT_EVIDENCE,"요청한 정보는 현재 등록된 연구실 자료로 확인할 수 없어요.");
        if(p.scope()==Scope.TOPIC && p.requiredCriteria().stream().noneMatch(c->c.kind()==EvidenceKind.RESEARCH))
            return empty(pending,Status.INSUFFICIENT_EVIDENCE,"요청한 연구 조건을 확인할 수 없어요.");
        if(p.scope()==Scope.CLARIFY) return empty(pending,Status.CLARIFY,p.clarification());
        Lab anchor=null;
        if(p.position()>0) {
            if(p.position()<=previous.lastIds().size()) anchor=labs.get(previous.lastIds().get(p.position()-1));
            if(anchor==null) return empty(pending,Status.CLARIFY,"직전 결과 중 어느 연구실을 말씀하셨나요?");
        } else if(!p.referenceName().isBlank()) {
            String name=canonical(p.referenceName());
            var found=labs.values().stream().filter(l->canonical(l.name()).equals(name)||canonical(l.professor()).equals(name)).toList();
            if(found.size()!=1) return empty(pending,Status.CLARIFY,"기준으로 삼을 연구실이나 교수님의 이름을 조금 더 정확히 알려주세요.");
            anchor=found.getFirst();
        } else if(p.scope()==Scope.CURRENT||p.scope()==Scope.SIMILAR) {
            anchor=opened!=null?opened:previous.lastIds().size()==1?labs.get(previous.lastIds().getFirst()):null;
            if(anchor==null) return empty(pending,Status.CLARIFY,"어느 연구실을 기준으로 볼까요?");
        }
        boolean useReviews=p.reviews() || p.scope()==Scope.ENVIRONMENT || !p.requiredRatings().isEmpty()
                || p.requiredCriteria().stream().anyMatch(c->c.kind()==EvidenceKind.REVIEW);
        var requiredFacts=p.requiredRatings().isEmpty() ? Map.<Long,ChatReviewEvidence.Facts>of() : reviews.load(labs.keySet());
        var researchPool=p.requiredRatings().isEmpty() ? labs.values() : labs.values().stream()
                .filter(l->requiredFacts.containsKey(l.id()) && requiredFacts.get(l.id()).counts().keySet().containsAll(p.requiredRatings())).toList();
        List<Lab> candidates=switch(p.scope()) {
            case CURRENT -> List.of(anchor);
            case PREVIOUS -> anchor==null ? previous.lastIds().stream().map(labs::get).filter(Objects::nonNull).toList()
                    : previous.lastIds().contains(anchor.id()) ? List.of(anchor) : List.of();
            case ENVIRONMENT -> reviews.candidates(user,!p.requiredRatings().isEmpty()).stream().map(labs::get).filter(Objects::nonNull).toList();
            case SIMILAR,TOPIC -> search.search(researchPool,p.terms(),
                    p.scope()==Scope.SIMILAR?LabTopicSearch.referenceForQuestion(anchor,question):null,p.department());
            default -> List.of();
        };
        String explicitField=RequiredEvidence.explicitRegisteredField(question,labs.values());
        var eligible=candidates.stream().filter(l->l.department().contains(p.department()))
                .filter(l->explicitField.isEmpty() || l.fields().stream().anyMatch(f->RequiredEvidence.sameField(explicitField,f))).toList();
        var facts=!p.requiredRatings().isEmpty()?requiredFacts:useReviews?reviews.load(eligible.stream().map(Lab::id).toList()):Map.<Long,ChatReviewEvidence.Facts>of();
        var packets=new ArrayList<Candidate>();
        for(Lab lab:eligible) {
            var f=facts.get(lab.id());
            if(p.scope()==Scope.CURRENT && useReviews && f==null) continue;
            if(!p.requiredRatings().isEmpty() && (f==null || !f.counts().keySet().containsAll(p.requiredRatings()))) continue;
            var sources=sources(lab,f,article);
            packets.add(new Candidate(lab.id(),lab.name(),lab.fields(),sources));
            if(packets.size()==10) break;
        }
        if(packets.isEmpty()) return empty(pending,Status.INSUFFICIENT_EVIDENCE,
                useReviews ? "선택한 연구실과 조건을 뒷받침하는 공개 후기 자료를 찾지 못했어요." : "");
        input.put("plan",p); input.put("candidates",packets);
        List<Source> referenceSources=p.scope()==Scope.SIMILAR && anchor!=null ? anchor.sources() : List.of();
        if(!referenceSources.isEmpty()) input.put("referenceLab",referenceSources);
        Decision answer=claude.call("answer",input,Decision.class);
        if(answer==null||answer.status()==null||answer.choices()==null||answer.choices().size()>3) throw ChatFailure.invalid();
        if(answer.status()!=Status.ANSWERED) {
            if(!answer.choices().isEmpty()) throw ChatFailure.invalid();
            return empty(pending,answer.status(),answer.clarification());
        }
        if(answer.choices().isEmpty()) throw ChatFailure.invalid();
        var proposed=new LinkedHashMap<Long,List<Source>>();
        var registeredFields=new LinkedHashMap<Long,List<String>>();
        for(Choice choice:answer.choices()){
            Candidate candidate=packets.stream().filter(x->x.laboratoryId()==choice.laboratoryId()).findFirst().orElseThrow(ChatFailure::invalid);
            proposed.put(candidate.laboratoryId(),candidate.sources());
            registeredFields.put(candidate.laboratoryId(),candidate.registeredFields());
        }
        var verified=RequiredEvidence.verify(claude,question,p,explicitField,proposed,registeredFields,answer.choices());
        var matches=new ArrayList<Match>();
        var cited=new LinkedHashSet<Source>();
        var ids=new LinkedHashSet<Long>();
        for(Choice c:answer.choices()) {
            Candidate lab=packets.stream().filter(x->x.laboratoryId()==c.laboratoryId()).findFirst().orElseThrow(ChatFailure::invalid);
            if(!ids.add(c.laboratoryId())||c.reason()==null||c.reason().isBlank()||c.evidenceRefs()==null||c.evidenceRefs().isEmpty()) throw ChatFailure.invalid();
            var allowedSources=new ArrayList<>(lab.sources());
            allowedSources.addAll(referenceSources);
            var refs=new LinkedHashSet<>(c.evidenceRefs().stream().map(ref->allowedSources.stream()
                    .filter(x->x.ref().equals(ref)).findFirst().orElseThrow(ChatFailure::invalid)).toList());
            if(!verified.containsKey(lab.laboratoryId())) continue;
            if((p.scope()==Scope.TOPIC||p.scope()==Scope.SIMILAR) && refs.stream().noneMatch(x->x.laboratoryId()==lab.laboratoryId()
                    && (x.kind().equals("RESEARCH_FIELD")||x.kind().equals("LAB_DESCRIPTION")))) throw ChatFailure.invalid();
            if((p.scope()==Scope.ENVIRONMENT || (p.scope()==Scope.CURRENT && useReviews) || !p.requiredRatings().isEmpty())
                    && refs.stream().noneMatch(x->x.kind().startsWith("REVIEW"))) throw ChatFailure.invalid();
            if(origin.entry()==Entry.NEWS && p.scope()==Scope.CURRENT && !useReviews && !article.isEmpty()
                    && question.contains("기사") && refs.stream().noneMatch(x->x.kind().equals("ARTICLE_FIELD"))) throw ChatFailure.invalid();
            refs.addAll(verified.getOrDefault(lab.laboratoryId(),List.of()));
            if(!explicitField.isEmpty()) lab.sources().stream().filter(s->s.kind().equals("RESEARCH_FIELD")).forEach(refs::add);
            if(!p.requiredRatings().isEmpty()) lab.sources().stream().filter(s->s.kind().equals("REVIEW_COUNTS")).forEach(refs::add);
            cited.addAll(refs);
            String reason=c.reason();
            if((p.scope()==Scope.TOPIC || p.scope()==Scope.SIMILAR) && !useReviews &&
                    refs.stream().noneMatch(x->x.laboratoryId()==lab.laboratoryId() && x.kind().equals("LAB_DESCRIPTION"))) {
                reason=registeredFieldReason(lab.registeredFields(),p.terms(),c.reason(),p.scope()==Scope.SIMILAR?anchor:null);
            }
            matches.add(new Match(lab.laboratoryId(),lab.name(),reason,refs.stream().map(Source::ref).toList()));
        }
        var finalMatches=RequiredEvidence.directFieldMatches(matches,p.requiredCriteria(),labs);
        if(finalMatches.isEmpty()) return empty(pending,Status.INSUFFICIENT_EVIDENCE,"모든 필수 조건을 함께 확인할 수 있는 연구실 자료가 없어요.");
        var acceptedIds=finalMatches.stream().map(Match::laboratoryId).toList();
        var usedRefs=new HashSet<String>();
        finalMatches.forEach(m->usedRefs.addAll(m.evidenceRefs()));
        return new Result(new State(p,acceptedIds),Status.ANSWERED,finalMatches,cited.stream().filter(s->usedRefs.contains(s.ref())).toList(),
                finalMatches.size()==answer.choices().size()?answer.clarification():"");
    }

    private static String canonical(String name) {
        return LabTopicSearch.normalize(name).replace(" ","").replace("교수님","").replace("교수","").replace("연구실","");
    }
    static String registeredFieldReason(List<String> fields,List<String> terms,String explanation,Lab reference) {
        if(fields.isEmpty()) throw ChatFailure.invalid();
        Map<String,Integer> scores=new LinkedHashMap<>();
        for(String field:fields) {
            String label=LabTopicSearch.normalize(field);
            int score=LabTopicSearch.normalize(explanation).contains(label)?6:0;
            if(reference!=null && reference.fields().contains(field)) score+=3;
            for(String term:terms) {
                String word=LabTopicSearch.normalize(term);
                if(word.length()>1 && (label.contains(word)||word.contains(label))) score+=2;
            }
            scores.put(field,score);
        }
        var ranked=scores.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).toList();
        var selected=ranked.stream().filter(e->e.getValue()>0).limit(3).map(Map.Entry::getKey).toList();
        if(selected.isEmpty()) return "공개된 등록 분야에는 "+quoteFields(fields.stream().limit(3).toList())+" 등이 있어요.";
        if(reference!=null) {
            var shared=selected.stream().filter(reference.fields()::contains).toList();
            if(!shared.isEmpty()) return "두 연구실 모두 "+quoteFields(shared)+" 분야를 등록했어요.";
        }
        return "질문과 관련해 확인할 수 있는 등록 분야는 다음과 같아요. "+quoteFields(selected);
    }
    private static String quoteFields(List<String> fields) {
        return String.join(", ",fields.stream().map(f->"‘"+f+"’").toList());
    }
    private List<Source> articleEvidence(Origin origin) {
        if(origin.entry()!=Entry.NEWS) return List.of();
        if(!newsEnabled) throw ChatFailure.missing();
        var article=catalog.article(origin.articleId(),origin.laboratoryId(),preview);
        if(article.isEmpty()) throw ChatFailure.missing();
        return article;
    }
    private static List<Source> sources(Lab lab, ChatReviewEvidence.Facts f, List<Source> article) {
        List<Source> result=new ArrayList<>(lab.sources());
        article.stream().filter(a->a.laboratoryId()==lab.id()).forEach(result::add);
        if(f!=null) {
            result.add(new Source(lab.id()+"-r","REVIEW_COUNTS",lab.id(),f.display()));
            for(int i=0;i<f.comments().size();i++) result.add(new Source(lab.id()+"-c"+i,"REVIEW_TEXT",lab.id(),f.comments().get(i)));
        }
        return result;
    }
    void verify(Origin origin,Result result) {
        var labs=catalog.current();
        if(origin.laboratoryId()!=null&&!labs.containsKey(origin.laboratoryId())) throw ChatFailure.conflict();
        var article=articleEvidence(origin);
        if(result.matches().isEmpty()) return;
        var reviewIds=result.sources().stream().filter(x->x.kind().startsWith("REVIEW")).map(Source::laboratoryId).distinct().toList();
        var facts=reviewIds.isEmpty()?Map.<Long,ChatReviewEvidence.Facts>of():reviews.load(reviewIds);
        var current=new HashSet<Source>();
        for(Match match:result.matches()) {
            Lab lab=labs.get(match.laboratoryId());
            if(lab==null||!match.name().equals(lab.name())) throw ChatFailure.conflict();
            current.addAll(sources(lab,facts.get(lab.id()),article));
        }
        if(result.state().plan().scope()==Scope.SIMILAR) {
            for(Source source:result.sources()) {
                Lab citedLab=labs.get(source.laboratoryId());
                if(citedLab!=null) current.addAll(citedLab.sources());
            }
        }
        if(!current.containsAll(result.sources())) throw ChatFailure.conflict();
    }
}
