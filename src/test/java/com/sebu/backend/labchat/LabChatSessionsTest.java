package com.sebu.backend.labchat;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.sebu.backend.labchat.LabChatModels.*;

class LabChatSessionsTest {
    final LabChatEngine engine=mock(LabChatEngine.class);
    final LabChatSessions sessions=new LabChatSessions(engine);
    final UUID id=UUID.randomUUID();
    Message first(String question) { return new Message(Entry.SEARCH,null,null,null,null,id,question); }
    Message next(UUID session,int turn) { return new Message(null,null,null,session,turn,UUID.randomUUID(),"다른 곳은요?"); }
    void stub() {
        when(engine.ask(anyLong(),any(),any(),anyString())).thenReturn(
                new LabChatEngine.Result(State.empty(),Status.INSUFFICIENT_EVIDENCE,List.of(),List.of(),""));
    }
    @Test void identicalRetryCallsClaudeWorkflowOnceAndChangedQuestionConflicts() {
        stub();
        Response response=sessions.send(7,first("의료 영상 연구실"));
        assertThat(sessions.send(7,first("의료 영상 연구실"))).isEqualTo(response);
        verify(engine,times(1)).ask(anyLong(),any(),any(),anyString());
        assertThatThrownBy(()->sessions.send(7,first("로봇 연구실"))).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
    }
    @Test void followupRestrictedToAccountAndExpectedTurn() {
        stub(); var response=sessions.send(7,first("의료 영상 연구실"));
        assertThatThrownBy(()->sessions.send(8,next(response.sessionId(),1))).hasFieldOrPropertyWithValue("code","CHAT_NOT_FOUND");
        assertThatThrownBy(()->sessions.send(7,next(response.sessionId(),2))).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
        assertThat(sessions.send(7,next(response.sessionId(),1)).turn()).isEqualTo(2);
    }
    @Test void replayChecksCurrentSourcesBeforeReturningSavedText() {
        stub();sessions.send(7,first("보행자 검출"));
        doThrow(ChatFailure.conflict()).when(engine).verify(any(),any());
        assertThatThrownBy(()->sessions.send(7,first("보행자 검출"))).hasFieldOrPropertyWithValue("code","CHAT_CHANGED");
    }
    @Test void contactsAndStudentIdsDoNotLeaveServer() {
        assertThat(LabChatSessions.scrub("demo@example.org 010-1234-5678 22010000 로봇")).isEqualTo("로봇");
        assertThat(sessions.send(7,first("demo@example.org")).status()).isEqualTo(Status.CLARIFY);
        verify(engine,never()).ask(anyLong(),any(),any(),anyString());
    }
    @Test void newsNeedsBothArticleAndLab() {
        var message=new Message(Entry.NEWS,10L,null,null,null,id,"기사에 대해 알려줘");
        assertThatThrownBy(()->sessions.send(7,message)).hasFieldOrPropertyWithValue("code","CHAT_INPUT");
        verifyNoInteractions(engine);
    }
}
