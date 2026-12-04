package com.sebu.backend.labchat;

import org.springframework.http.HttpStatus;

class ChatFailure extends RuntimeException {
    final HttpStatus status;
    final String code;
    ChatFailure(HttpStatus status,String code,String message) { super(message);this.status=status;this.code=code; }
    static ChatFailure invalid(){
        int line=StackWalker.getInstance().walk(frames->frames.skip(1)
                .filter(f->f.getClassName().startsWith("com.sebu.backend.labchat.")).findFirst()
                .map(StackWalker.StackFrame::getLineNumber).orElse(-1));
        com.sebu.backend.global.logging.OperationalLog.labChatInvalidAnswer(line);
        return new ChatFailure(HttpStatus.BAD_GATEWAY,"CHAT_INVALID_ANSWER","답변 근거를 확인하지 못했어요. 다시 질문해 주세요.");
    }
    static ChatFailure missing(){return new ChatFailure(HttpStatus.NOT_FOUND,"CHAT_NOT_FOUND","대화나 연구실을 찾을 수 없어요. 새로 열어 주세요.");}
    static ChatFailure conflict(){return new ChatFailure(HttpStatus.CONFLICT,"CHAT_CHANGED","대화나 근거가 바뀌었어요. 새 대화를 열어 주세요.");}
    static ChatFailure limit(){return new ChatFailure(HttpStatus.TOO_MANY_REQUESTS,"CHAT_LIMIT","요청이 많아요. 잠시 뒤 다시 시도해 주세요.");}
    static ChatFailure bad(){return new ChatFailure(HttpStatus.BAD_REQUEST,"CHAT_INPUT","질문과 시작 화면을 확인해 주세요.");}
    static ChatFailure unavailable(){return new ChatFailure(HttpStatus.SERVICE_UNAVAILABLE,"CHAT_UNAVAILABLE","지금 AI 답변을 받을 수 없어요. 기존 연구실 탐색을 이용할 수 있어요.");}
}
