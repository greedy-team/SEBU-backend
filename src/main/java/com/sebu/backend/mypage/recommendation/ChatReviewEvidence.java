package com.sebu.backend.mypage.recommendation;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.sebu.backend.mypage.recommendation.LaboratoryCandidateSelector.Review;

/** Supplies the same public review population and disclosure rules as MyPage. */
@Component
@Profile("ai-local")
@RequiredArgsConstructor
public class ChatReviewEvidence {
    private final LaboratoryRecommendationRepository repository;
    private final LaboratoryPreferenceService preferences;
    private static final Map<String,String> LABELS=Map.ofEntries(
            Map.entry("LOW","연구 강도 낮음"),Map.entry("MEDIUM","연구 강도 보통"),Map.entry("HIGH","연구 강도 높음"),
            Map.entry("NONE","인건비 없음"),Map.entry("SMALL_AMOUNT","인건비 소액"),Map.entry("SUFFICIENT","인건비 충분"),
            Map.entry("COMPETITIVE","경쟁적"),Map.entry("NORMAL","분위기 보통"),Map.entry("COOPERATIVE","협력적"),
            Map.entry("RESEARCH_IMMERSION","연구 몰입"),Map.entry("STUDY_RESEARCH_BALANCE","학업·연구 병행"),
            Map.entry("FREE_ATMOSPHERE","자유로운 분위기"),Map.entry("STRUCTURED_RESEARCH_GUIDANCE","체계적인 지도"),
            Map.entry("PROFESSOR_COMMUNICATION","교수님과 소통"),Map.entry("ACTIVE_FEEDBACK","활발한 피드백"),
            Map.entry("PROJECT_OPPORTUNITY","프로젝트 참여"),Map.entry("DIVERSE_RESEARCH_EXPERIENCE","다양한 연구 경험"),
            Map.entry("INTEREST_FIELD_RESEARCH","관심 분야 연구"),Map.entry("CAREER_CONNECTION","진로 연계"));
    public record Facts(Map<String,Long> counts, int sample, List<String> comments) {
        public String display() {
            var labels=counts.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e->LABELS.get(e.getKey())+" "+e.getValue()+"건").toList();
            return "최근 공개 후기 "+sample+"건 중 "+String.join(", ",labels);
        }
    }

    public LaboratoryPreferenceModels.Selection preference(long user) {
        var pref=preferences.find(user);
        return pref==null?null:pref.selection();
    }
    public List<Long> candidates(long user, boolean override) {
        var ratings=repository.activeRatings();
        var preference=preference(user);
        if(preference!=null && !override) return LaboratoryCandidateSelector.select(preference,ratings,5,5).stream()
                .map(LaboratoryCandidateSelector.Candidate::laboratoryId).toList();
        return ratings.stream().sorted(Comparator.comparing(Review::createdAt).reversed())
                .map(Review::laboratoryId).distinct().toList();
    }
    public Map<Long,Facts> load(Collection<Long> labIds) {
        var groups=new LinkedHashMap<Long,List<Review>>();
        repository.activeRatings().stream().filter(r->labIds.contains(r.laboratoryId()))
                .sorted(Comparator.comparing(Review::createdAt).thenComparingLong(Review::id).reversed())
                .forEach(r->groups.computeIfAbsent(r.laboratoryId(),id->new ArrayList<>()).add(r));
        var ids=groups.values().stream().flatMap(rs->rs.stream().limit(5)).map(Review::id).toList();
        var rows=repository.evidence(ids,false);
        Map<Long,Facts> result=new LinkedHashMap<>();
        for(var group:groups.entrySet()) {
            Map<String,Long> counts=new TreeMap<>();
            List<String> comments=new ArrayList<>();
            int sample=0;
            for(var item:group.getValue().stream().limit(5).toList()) {
                var row=rows.get(item.id());
                if(row==null) continue;
                var r=row.review();
                sample++;
                counts.merge(r.researchIntensity().name(),1L,Long::sum);
                counts.merge(r.compensation().name(),1L,Long::sum);
                counts.merge(r.atmosphere().name(),1L,Long::sum);
                r.tags().forEach(t->counts.merge(t.name(),1L,Long::sum));
                String publicText=ReviewDisclosure.shareableText(row.content());
                if(!publicText.isBlank()) comments.add(publicText);
            }
            if(sample>0) result.put(group.getKey(),new Facts(Map.copyOf(counts),sample,List.copyOf(comments)));
        }
        return result;
    }
}
