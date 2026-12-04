package com.sebu.backend.labchat;

import com.github.benmanes.caffeine.cache.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import static com.sebu.backend.labchat.LabChatModels.*;

@Service
@Profile("ai-local")
class LabChatSessions {
    private final LabChatEngine engine;
    private record Key(long user,UUID session) {}
    private record Receipt(String digest,LabChatEngine.Result result,Response response) {}
    private static final class Conversation {
        final Origin origin;
        State state=State.empty();
        final Map<UUID,Receipt> receipts=new HashMap<>();
        Conversation(Origin origin) { this.origin=origin; }
    }
    private final Cache<Key,Conversation> sessions=Caffeine.newBuilder().maximumSize(2000)
            .expireAfterAccess(Duration.ofMinutes(30)).build();
    private final Cache<Long,AtomicInteger> budgets=Caffeine.newBuilder().maximumSize(2000)
            .expireAfterWrite(Duration.ofMinutes(10)).build();
    private static final Pattern PRIVATE=Pattern.compile("(?i)[\\w.%+-]+@[\\w.-]+\\.[a-z]{2,}|(?:\\+82[- .]?)?0?1[016789][- .]?\\d{3,4}[- .]?\\d{4}|(?<!\\d)\\d{7,}(?!\\d)|sk-[A-Za-z0-9_-]+|https?://\\S+|(?:제|내)\\s*이름은?\\s*[가-힣]{2,5}");
    LabChatSessions(LabChatEngine engine) { this.engine=engine; }
    static String scrub(String input) { return PRIVATE.matcher(input).replaceAll(" ").strip(); }
    Response send(long user,Message message) {
        boolean first=message.sessionId()==null;
        Origin origin=new Origin(message.entry(),message.articleId(),message.laboratoryId());
        if(first) {
            if(origin.entry()==null || message.expectedTurn()!=null ||
                    (origin.entry()==Entry.NEWS && (origin.articleId()==null||origin.laboratoryId()==null)) ||
                    (origin.entry()!=Entry.NEWS && origin.articleId()!=null)) throw ChatFailure.bad();
        } else if(origin.entry()!=null||origin.articleId()!=null||origin.laboratoryId()!=null||message.expectedTurn()==null) throw ChatFailure.bad();
        UUID id=first?message.messageId():message.sessionId();
        Key key=new Key(user,id);
        Conversation session=first?sessions.get(key,k->new Conversation(origin)):sessions.getIfPresent(key);
        if(session==null) throw ChatFailure.missing();
        synchronized(session) {
            String digest=digest(message);
            var receipt=session.receipts.get(message.messageId());
            if(receipt!=null) {
                if(!receipt.digest().equals(digest)) throw ChatFailure.conflict();
                engine.verify(session.origin,receipt.result());
                return receipt.response();
            }
            int turn=session.receipts.size();
            if(first ? turn!=0||!origin.equals(session.origin) : message.expectedTurn()!=turn) throw ChatFailure.conflict();
            if(turn>=20 || budgets.get(user,k->new AtomicInteger()).incrementAndGet()>30) throw ChatFailure.limit();
            String question=scrub(message.question());
            var result=question.length()<2?new LabChatEngine.Result(session.state,Status.CLARIFY,List.of(),List.of(),"관심 있는 연구 주제나 조건을 알려주세요."):
                    engine.ask(user,session.origin,session.state,question);
            engine.verify(session.origin,result);
            String answer=switch(result.status()) {
                case ANSWERED -> "질문과 연결되는 연구실을 찾았어요.";
                case CLARIFY -> "조건을 조금 더 알려주세요.";
                case INSUFFICIENT_EVIDENCE -> "등록된 자료로는 이 조건을 확인하기 어려워요.";
            };
            var response=new Response(id,turn+1,result.status(),answer,result.matches(),result.sources(),result.clarification());
            session.state=result.state();
            session.receipts.put(message.messageId(),new Receipt(digest,result,response));
            return response;
        }
    }
    private static String digest(Message message) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(message.toString().getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
