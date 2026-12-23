-- 회원 간 차단 관계와 최근 차단 순 및 양방향 조회 인덱스를 추가한다.
create table member_block (
  blocker_id uuid not null references member_account(id),
  blocked_id uuid not null references member_account(id),
  blocked_at timestamptz not null default clock_timestamp(),
  primary key (blocker_id, blocked_id),
  check (blocker_id <> blocked_id)
);

create index member_block_by_blocker on member_block (blocker_id, blocked_at desc, blocked_id desc);
create index member_block_by_blocked on member_block (blocked_id, blocker_id);
