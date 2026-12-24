-- 게시글 삭제 시각과 모집글 조건 및 마감 상태를 저장한다.
alter table post add column deleted_at timestamptz;

create table post_recruitment (
  post_id uuid primary key references post(id),
  theme_id uuid not null references theme(id),
  party_id uuid references party(id),
  expected_at timestamptz not null,
  additional_players integer not null check (additional_players >= 1),
  closed_at timestamptz
);

create index post_active_order on post (created_at desc, id desc)
  where deleted_at is null and created_at is not null;

create index post_author_active_order on post (author_id, created_at desc, id desc)
  where deleted_at is null and created_at is not null;

create index post_recruitment_open on post_recruitment (expected_at)
  where closed_at is null;
