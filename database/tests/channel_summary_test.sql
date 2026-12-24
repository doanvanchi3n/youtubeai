-- Chạy sau schema.sql. Kênh có 2 video (100 + 50 view), video đầu có 3 bình luận.
-- Kết quả đúng: 150 view, 3 bình luận. Bản view cũ trả về 350 view.
INSERT INTO channels (id, user_id, channel_id, channel_name)
SELECT 1, id, 'UC1', 'Demo' FROM users WHERE email = 'admin@example.com';
INSERT INTO videos (id, channel_id, video_id, title, view_count, like_count, comment_count)
VALUES (1, 1, 'v1', 'A', 100, 10, 3), (2, 1, 'v2', 'B', 50, 5, 0);
INSERT INTO comments (video_id, comment_id, author_name, content)
VALUES (1, 'c1', 'u', 'x'), (1, 'c2', 'u', 'y'), (1, 'c3', 'u', 'z');

SELECT CONCAT_WS(',', actual_video_count, total_video_views, total_likes, total_comment_count) AS result
FROM v_channel_summary WHERE id = 1;
