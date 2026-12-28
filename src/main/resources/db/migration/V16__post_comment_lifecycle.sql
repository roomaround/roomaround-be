-- 댓글 작성 시각, 삭제 시각과 목록 조회 인덱스를 추가한다.
alter table post_comment
  add column created_at timestamptz not null default clock_timestamp(),
  add column deleted_at timestamptz;

create index post_comment_post_order on post_comment (post_id, created_at desc, id desc);

create index post_comment_author_order on post_comment (author_id, created_at desc, id desc)
  where deleted_at is null;
