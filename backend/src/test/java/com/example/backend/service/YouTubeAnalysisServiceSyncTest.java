package com.example.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.example.backend.dto.youtube.YouTubeChannelInfo;
import com.example.backend.dto.youtube.YouTubeCommentInfo;
import com.example.backend.dto.youtube.YouTubeVideoInfo;
import com.example.backend.model.Channel;
import com.example.backend.model.Comment;
import com.example.backend.model.User;
import com.example.backend.model.Video;
import com.example.backend.repository.CommentRepository;
import com.example.backend.repository.VideoRepository;
import com.example.backend.repository.VideoStatsHistoryRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Đồng bộ lại một kênh không được làm mất lịch sử, bình luận hay kết quả sentiment. */
@DataJpaTest
@Import({YouTubeAnalysisService.class, VideoStatsHistoryService.class})
class YouTubeAnalysisServiceSyncTest {

    @Autowired private YouTubeAnalysisService service;
    @Autowired private VideoRepository videos;
    @Autowired private CommentRepository comments;
    @Autowired private VideoStatsHistoryRepository history;
    @Autowired private TestEntityManager em;
    @MockitoBean private YouTubeApiService api;

    private Long channelId;

    @BeforeEach
    void setUp() {
        User user = new User();
        user.setEmail("owner@example.com");
        user.setPassword("x");
        user.setUsername("owner");
        em.persist(user);

        Channel channel = new Channel();
        channel.setUser(user);
        channel.setChannelId("UC1");
        channel.setChannelName("Demo");
        channelId = em.persistAndGetId(channel, Long.class);

        when(api.getChannelById("UC1")).thenReturn(YouTubeChannelInfo.builder()
            .channelId("UC1").title("Demo").uploadsPlaylistId("UU1").viewCount(100L).videoCount(1).build());
        youtubeReturnsVideos(video("v1", 100L));
        youtubeReturnsComment("Video rất hay");
    }

    @Test
    void resyncKeepsVideoIdAndAddsSnapshot() {
        sync(true);
        Long originalId = videos.findByVideoId("v1").orElseThrow().getId();

        youtubeReturnsVideos(video("v1", 150L));
        sync(false);

        Video video = videos.findByVideoId("v1").orElseThrow();
        assertThat(video.getId()).isEqualTo(originalId);
        assertThat(video.getViewCount()).isEqualTo(150L);
        assertThat(history.findAll()).extracting("viewCount").containsExactlyInAnyOrder(100L, 150L);
    }

    @Test
    void nightlySyncWithoutCommentsKeepsCommentsAndSentiment() {
        sync(true);
        markAnalyzed();

        sync(false);

        assertThat(comments.findAll()).singleElement()
            .satisfies(comment -> assertThat(comment.getSentiment()).isEqualTo("positive"));
    }

    @Test
    void editedCommentIsQueuedForAnalysisAgain() {
        sync(true);
        markAnalyzed();

        youtubeReturnsComment("Xem lại thấy chán");
        sync(true);

        Comment comment = comments.findByCommentId("c1").orElseThrow();
        assertThat(comments.count()).isEqualTo(1);
        assertThat(comment.getContent()).isEqualTo("Xem lại thấy chán");
        assertThat(comment.getIsAnalyzed()).isFalse();
        assertThat(comment.getSentiment()).isNull();
    }

    @Test
    void duplicateItemsFromApiAreStoredOnce() {
        youtubeReturnsVideos(video("v1", 100L), video("v1", 100L));
        sync(true);
        assertThat(videos.count()).isEqualTo(1);
    }

    /** Mỗi lần đồng bộ thật chạy trong transaction riêng, nên xóa persistence context giữa các lần. */
    private void sync(boolean includeComments) {
        em.flush();
        em.clear();
        service.refreshChannel(em.find(Channel.class, channelId), includeComments);
        em.flush();
        em.clear();
    }

    private void markAnalyzed() {
        Comment comment = comments.findByCommentId("c1").orElseThrow();
        comment.setSentiment("positive");
        comment.setIsAnalyzed(true);
        comments.saveAndFlush(comment);
    }

    private void youtubeReturnsVideos(YouTubeVideoInfo... infos) {
        when(api.getAllVideosFromUploads(anyString(), anyInt())).thenReturn(List.of(infos));
    }

    private void youtubeReturnsComment(String text) {
        when(api.getComments(anyString(), anyInt())).thenReturn(List.of(YouTubeCommentInfo.builder()
            .commentId("c1").videoId("v1").authorName("viewer").textDisplay(text).likeCount(1).build()));
    }

    private static YouTubeVideoInfo video(String id, long views) {
        return YouTubeVideoInfo.builder()
            .videoId(id).channelId("UC1").title("Video " + id)
            .viewCount(views).likeCount(10L).commentCount(1).build();
    }
}
