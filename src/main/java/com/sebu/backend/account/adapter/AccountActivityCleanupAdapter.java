package com.sebu.backend.account.adapter;

import com.sebu.backend.account.port.ActivityCleanupPort;
import com.sebu.backend.bookmark.repository.BookmarkRepository;
import com.sebu.backend.community.bookmark.repository.CommunityPostBookmarkRepository;
import com.sebu.backend.community.like.repository.CommunityPostLikeRepository;
import com.sebu.backend.mypage.recommendation.LaboratoryPreferenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
@RequiredArgsConstructor
public class AccountActivityCleanupAdapter implements ActivityCleanupPort {
    private final BookmarkRepository bookmarkRepository;
    private final CommunityPostBookmarkRepository postBookmarkRepository;
    private final CommunityPostLikeRepository postLikeRepository;
    private final Optional<LaboratoryPreferenceService> laboratoryPreferences;

    @Override
    public void deleteAllByUserId(Long userId) {
        bookmarkRepository.deleteAllByUserId(userId);
        postBookmarkRepository.deleteAllByUserId(userId);
        postLikeRepository.deleteAllByUserId(userId);
        laboratoryPreferences.ifPresent(service -> service.deleteForAccount(userId));
    }
}
