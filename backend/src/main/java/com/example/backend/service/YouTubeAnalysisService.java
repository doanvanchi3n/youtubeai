package com.example.backend.service;

import com.example.backend.dto.response.AnalyzeUrlResponse;
import com.example.backend.dto.youtube.YouTubeChannelInfo;
import com.example.backend.dto.youtube.YouTubeCommentInfo;
import com.example.backend.dto.youtube.YouTubeVideoInfo;
import com.example.backend.exception.BadRequestException;
import com.example.backend.exception.ResourceNotFoundException;
import com.example.backend.model.Analytics;
import com.example.backend.model.Channel;
import com.example.backend.model.Comment;
import com.example.backend.model.User;
import com.example.backend.model.Video;
import com.example.backend.repository.AnalyticsRepository;
import com.example.backend.repository.ChannelRepository;
import com.example.backend.repository.CommentRepository;
import com.example.backend.repository.UserRepository;
import com.example.backend.repository.VideoRepository;
import com.example.backend.util.YouTubeUrlParser;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Slf4j
public class YouTubeAnalysisService {
    
    private final YouTubeApiService youTubeApiService;
    private final ChannelRepository channelRepository;
    private final VideoRepository videoRepository;
    private final AnalyticsRepository analyticsRepository;
    private final UserRepository userRepository;
    private final CommentRepository commentRepository;
    private final VideoStatsHistoryService videoStatsHistoryService;
    
    @Value("${youtube.sync.max-videos:0}")
    private int maxVideosToSync;
    
    @Value("${youtube.sync.comments-per-video:0}")
    private int maxCommentsPerVideo;
    
    @Value("${youtube.sync.fetch-comments.analyze:true}")
    private boolean fetchCommentsOnAnalyze;
    
    /**
     * Phân tích và đồng bộ kênh YouTube
     * 
     * LUỒNG XỬ LÝ:
     * 1. Validate URL không rỗng
     * 2. Parse URL → Xác định loại URL (channel ID, handle, username)
     * 3. Gọi YouTube API → Lấy channel info (tùy theo loại URL)
     * 4. Upsert channel vào database (tạo mới hoặc update nếu đã có)
     * 5. Fetch videos từ kênh
     * 6. Sync data: Lưu videos, comments (nếu cần), analytics
     * 
     * THAM SỐ:
     * - userId: ID của user (để gán channel cho user)
     * - url: YouTube channel URL (ví dụ: https://www.youtube.com/@channel hoặc https://www.youtube.com/channel/UC...)
     * 
     * TRẢ VỀ: AnalyzeUrlResponse (channelId, channelName, status: "success")
     * 
     * LƯU Ý: Method này được gọi bởi background task sau khi job được tạo
     */
    @Transactional
    public AnalyzeUrlResponse analyzeUrl(Long userId, String url) {
        // 1. Validate URL
        if (!StringUtils.hasText(url)) {
            throw new BadRequestException("URL không được để trống");
        }
        
        // 2. Lấy user từ database
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
        
        // 3. Parse URL → Xác định loại URL (CHANNEL, CHANNEL_HANDLE, CHANNEL_USERNAME, VIDEO)
        YouTubeUrlParser.ParsedUrl parsedUrl;
        try {
            parsedUrl = YouTubeUrlParser.parse(url);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("URL YouTube không hợp lệ");
        }
        
        // 4. Gọi YouTube API → Lấy channel info (tùy theo loại URL)
        YouTubeChannelInfo channelInfo;
        switch (parsedUrl.getType()) {
            case CHANNEL -> channelInfo = youTubeApiService.getChannelById(parsedUrl.getId());
            case CHANNEL_HANDLE -> channelInfo = youTubeApiService.getChannelByHandle(parsedUrl.getId());
            case CHANNEL_USERNAME -> channelInfo = youTubeApiService.getChannelByUsername(parsedUrl.getId());
            case VIDEO -> throw new BadRequestException("Vui lòng dán URL của kênh YouTube, không hỗ trợ URL video.");
            default -> throw new BadRequestException("Không hỗ trợ loại URL này");
        }
        
        // 5. Upsert channel vào database (tạo mới hoặc update nếu đã có)
        Channel channel = upsertChannel(user, channelInfo);
        
        // 6. Fetch videos từ kênh
        List<YouTubeVideoInfo> videos = fetchChannelVideos(channelInfo);
        
        // 7. Sync data: Lưu videos, comments (nếu fetchCommentsOnAnalyze = true), analytics
        syncChannelData(channel, channelInfo, videos, fetchCommentsOnAnalyze);
        
        log.info("Đã đồng bộ {} video cho channel {}", videos.size(), channelInfo.getChannelId());
        
        return AnalyzeUrlResponse.builder()
            .channelInternalId(channel.getId())
            .channelId(channel.getChannelId())
            .channelName(channel.getChannelName())
            .status("success")
            .message("Đồng bộ dữ liệu thành công")
            .build();
    }
    
    /**
     * Upsert channel vào database (tạo mới hoặc update nếu đã có)
     * 
     * MỤC ĐÍCH: Đảm bảo channel được lưu với user đúng, update metadata nếu channel đã tồn tại
     * 
     * LUỒNG:
     * 1. Tìm channel trong database theo channelId
     * 2. Nếu không có → Tạo mới Channel entity
     * 3. Nếu có → Update metadata (title, description, subscriberCount, viewCount, ...)
     * 4. Gán user cho channel
     * 5. Lưu vào database
     * 
     * THAM SỐ:
     * - user: User entity (chủ sở hữu channel)
     * - info: YouTubeChannelInfo (metadata từ YouTube API)
     * 
     * TRẢ VỀ: Channel entity đã được lưu
     */
    private Channel upsertChannel(User user, YouTubeChannelInfo info) {
        // Tìm channel trong database theo channelId (nếu đã có)
        Channel channel = channelRepository.findByChannelId(info.getChannelId())
            .orElseGet(Channel::new); // Tạo mới nếu chưa có
        
        // Gán user cho channel
        channel.setUser(user);
        
        // Update metadata từ YouTube API
        channel.setChannelId(info.getChannelId());
        channel.setChannelName(info.getTitle());
        channel.setDescription(info.getDescription());
        channel.setAvatarUrl(info.getThumbnailUrl());
        channel.setSubscriberCount(info.getSubscriberCount());
        channel.setViewCount(info.getViewCount());
        if (info.getVideoCount() != null) {
            channel.setVideoCount(info.getVideoCount());
        }
        channel.setUploadsPlaylistId(info.getUploadsPlaylistId());
        return channelRepository.save(channel);
    }
    
    @Transactional
    public void refreshChannel(Channel channel, boolean includeComments) {
        YouTubeChannelInfo channelInfo = youTubeApiService.getChannelById(channel.getChannelId());
        List<YouTubeVideoInfo> videos = fetchChannelVideos(channelInfo);
        syncChannelData(channel, channelInfo, videos, includeComments);
    }
    
    private List<YouTubeVideoInfo> fetchChannelVideos(YouTubeChannelInfo channelInfo) {
        if (StringUtils.hasText(channelInfo.getUploadsPlaylistId())) {
            return youTubeApiService.getAllVideosFromUploads(channelInfo.getUploadsPlaylistId(), maxVideosToSync);
        }
        int limit = maxVideosToSync > 0 ? maxVideosToSync : 50;
        return youTubeApiService.getVideosByChannel(channelInfo.getChannelId(), limit);
    }
    
    private void syncChannelData(Channel channel, YouTubeChannelInfo channelInfo,
                                 List<YouTubeVideoInfo> videos, boolean includeComments) {
        List<Video> persistedVideos = upsertVideos(channel, videos);
        boolean shouldFetchComments = includeComments && maxCommentsPerVideo != 0;
        if (shouldFetchComments) {
            persistedVideos.forEach(video -> {
                List<YouTubeCommentInfo> comments = youTubeApiService.getComments(
                    video.getVideoId(), maxCommentsPerVideo);
                upsertComments(video, comments);
            });
        }
        updateAnalytics(channel, videos, channelInfo);
        videoStatsHistoryService.recordSnapshots(persistedVideos);
    }
    
    /**
     * Upsert video theo videoId của YouTube.
     *
     * Video đã có được cập nhật tại chỗ để giữ nguyên khóa chính, nhờ đó bình luận, kết quả sentiment
     * và lịch sử thống kê gắn với video không bị mất sau mỗi lần đồng bộ.
     * Video không còn trong phản hồi của YouTube vẫn được giữ lại cùng số liệu cuối cùng đã biết.
     */
    private List<Video> upsertVideos(Channel channel, List<YouTubeVideoInfo> videos) {
        Map<String, Video> videosById = new LinkedHashMap<>();
        videoRepository.findByChannelId(channel.getId())
            .forEach(video -> videosById.put(video.getVideoId(), video));
        
        Map<String, Video> toSave = new LinkedHashMap<>();
        videos.forEach(videoInfo -> {
            Video video = videosById.computeIfAbsent(videoInfo.getVideoId(), id -> new Video());
            video.setChannel(channel);
            video.setVideoId(videoInfo.getVideoId());
            video.setTitle(videoInfo.getTitle());
            video.setDescription(videoInfo.getDescription());
            video.setThumbnailUrl(videoInfo.getThumbnailUrl());
            video.setDuration(videoInfo.getDurationSeconds());
            video.setViewCount(videoInfo.getViewCount());
            video.setLikeCount(videoInfo.getLikeCount());
            video.setCommentCount(videoInfo.getCommentCount());
            video.setPublishedAt(videoInfo.getPublishedAt());
            toSave.put(videoInfo.getVideoId(), video);
        });
        return videoRepository.saveAll(toSave.values());
    }
    
    /**
     * Upsert bình luận theo commentId của YouTube.
     * Kết quả sentiment được giữ lại, trừ khi nội dung bình luận đã bị sửa.
     */
    private void upsertComments(Video video, List<YouTubeCommentInfo> comments) {
        if (comments == null || comments.isEmpty()) {
            return;
        }
        
        Map<String, Comment> commentsById = new LinkedHashMap<>();
        commentRepository.findByVideoId(video.getId())
            .forEach(comment -> commentsById.put(comment.getCommentId(), comment));
        
        Map<String, Comment> toSave = new LinkedHashMap<>();
        comments.forEach(commentInfo -> {
            Comment comment = commentsById.computeIfAbsent(commentInfo.getCommentId(), id -> new Comment());
            if (comment.getId() != null
                && !Objects.equals(comment.getContent(), commentInfo.getTextDisplay())) {
                comment.setSentiment(null);
                comment.setEmotion(null);
                comment.setSentimentScore(null);
                comment.setAnalyzedAt(null);
                comment.setIsAnalyzed(false);
            }
            comment.setVideo(video);
            comment.setCommentId(commentInfo.getCommentId());
            comment.setParentCommentId(commentInfo.getParentCommentId());
            comment.setAuthorName(commentInfo.getAuthorName());
            comment.setAuthorAvatar(commentInfo.getAuthorAvatar());
            comment.setContent(commentInfo.getTextDisplay());
            comment.setLikeCount(commentInfo.getLikeCount());
            comment.setPublishedAt(commentInfo.getPublishedAt());
            toSave.put(commentInfo.getCommentId(), comment);
        });
        commentRepository.saveAll(toSave.values());
    }
    
    private void updateAnalytics(Channel channel, List<YouTubeVideoInfo> videos, YouTubeChannelInfo info) {
        Long infoViews = info.getViewCount();
        long totalViews = infoViews != null ? infoViews : videos.stream()
            .map(YouTubeVideoInfo::getViewCount)
            .filter(Objects::nonNull)
            .mapToLong(Long::longValue)
            .sum();
        long totalLikes = videos.stream()
            .map(YouTubeVideoInfo::getLikeCount)
            .filter(Objects::nonNull)
            .mapToLong(Long::longValue)
            .sum();
        // Tổng bình luận theo YouTube, cùng nguồn với số trên dashboard.
        // Không đếm bảng comments vì bảng này chỉ chứa tối đa maxCommentsPerVideo bình luận mỗi video.
        long totalComments = videos.stream()
            .map(YouTubeVideoInfo::getCommentCount)
            .filter(Objects::nonNull)
            .mapToLong(Integer::longValue)
            .sum();
        
        Analytics analytics = analyticsRepository
            .findByChannelIdAndDate(channel.getId(), LocalDate.now())
            .orElseGet(Analytics::new);
        analytics.setChannel(channel);
        analytics.setDate(LocalDate.now());
        analytics.setViewCount(totalViews);
        analytics.setLikeCount(totalLikes);
        analytics.setCommentCount(Math.toIntExact(totalComments));
        analytics.setSubscriberCount(info.getSubscriberCount());
        analytics.setVideoCount(info.getVideoCount());
        analyticsRepository.save(analytics);
        
        channel.setViewCount(info.getViewCount());
        channel.setSubscriberCount(info.getSubscriberCount());
        channel.setVideoCount(info.getVideoCount());
        channel.setLastSyncedAt(LocalDateTime.now());
        channelRepository.save(channel);
    }
    
    public List<YouTubeVideoInfo> getCachedTopVideos(Channel channel) {
        List<YouTubeVideoInfo> infos = new ArrayList<>();
        videoRepository.findByChannelId(channel.getId()).forEach(video -> {
            infos.add(YouTubeVideoInfo.builder()
                .videoId(video.getVideoId())
                .channelId(channel.getChannelId())
                .title(video.getTitle())
                .description(video.getDescription())
                .thumbnailUrl(video.getThumbnailUrl())
                .publishedAt(video.getPublishedAt())
                .durationSeconds(video.getDuration())
                .viewCount(video.getViewCount())
                .likeCount(video.getLikeCount())
                .commentCount(video.getCommentCount())
                .tags(Collections.emptyList())
                .categoryId(null)
                .build());
        });
        
        infos.sort((left, right) -> Long.compare(
            engagementScore(right),
            engagementScore(left)
        ));
        return infos;
    }
    
    private long engagementScore(YouTubeVideoInfo video) {
        Long likeValue = video.getLikeCount();
        Integer commentValue = video.getCommentCount();
        long likes = likeValue != null ? likeValue : 0L;
        long comments = commentValue != null ? commentValue : 0L;
        return likes + comments;
    }
}

