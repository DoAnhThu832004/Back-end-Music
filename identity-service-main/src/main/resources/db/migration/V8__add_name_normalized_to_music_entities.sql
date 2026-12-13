-- V8: Thêm cột name_normalized VARCHAR(255) NULL và indexes cho song, artist, genre
-- Phục vụ tìm kiếm Tiếng Việt không dấu / có dấu chuẩn xác và xử lý triệt để đ/Đ

ALTER TABLE song ADD COLUMN name_normalized VARCHAR(255) NULL;
ALTER TABLE artist ADD COLUMN name_normalized VARCHAR(255) NULL;
ALTER TABLE genre ADD COLUMN name_normalized VARCHAR(255) NULL;

CREATE INDEX idx_song_name_normalized ON song (name_normalized);
CREATE INDEX idx_artist_name_normalized ON artist (name_normalized);
CREATE INDEX idx_genre_name_normalized ON genre (name_normalized);
