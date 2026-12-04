package com.sebu.backend.labchat;

import com.sebu.backend.auth.exception.AccessTokenInvalidException;
import com.sebu.backend.global.auth.CurrentUserProvider;
import com.sebu.backend.global.response.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static com.sebu.backend.labchat.LabChatModels.*;

@RestController
@Profile("ai-local")
@RequestMapping("/api/v1/users/me/lab-chat")
@RequiredArgsConstructor
class LabChatController {
    private final CurrentUserProvider currentUser;
    private final LabChatSessions sessions;
    @PostMapping("/messages")
    ResponseEntity<ApiResponse<Response>> send(@Valid @RequestBody Message message) {
        long user=currentUser.currentUserId().orElseThrow(AccessTokenInvalidException::new);
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(ApiResponse.success(sessions.send(user,message)));
    }
    @ExceptionHandler(ChatFailure.class)
    ResponseEntity<ApiResponse<Void>> failure(ChatFailure error) {
        return ResponseEntity.status(error.status).header("Cache-Control","private, no-store")
                .body(ApiResponse.failure(error.code,error.getMessage()));
    }
}
