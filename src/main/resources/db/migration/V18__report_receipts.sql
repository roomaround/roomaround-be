-- 신고 접수 영수증, 요청 키 멱등성, 댓글·파티 대상 확장과 운영자 통지 상태를 추가한다.
alter table report
  add column receipt_id uuid not null default gen_random_uuid(),
  add column request_id uuid,
  add column comment_id bigint references post_comment(id),
  add column party_id uuid references party(id),
  add column created_at timestamptz not null default clock_timestamp(),
  add column notification_status text not null default 'PENDING'
    check (notification_status in ('PENDING', 'SENDING', 'SENT', 'FAILED')),
  add column notification_attempts integer not null default 0 check (notification_attempts >= 0),
  add column notified_at timestamptz;

alter table report drop constraint if exists report_check;

alter table report
  add constraint report_exactly_one_target
    check (num_nonnulls(post_id, comment_id, member_id, party_id) = 1),
  add constraint report_receipt_id_unique unique (receipt_id),
  add constraint report_reporter_request_unique unique (reporter_id, request_id);

create unique index report_reporter_post_unique
  on report (reporter_id, post_id)
  where post_id is not null and request_id is not null;

create unique index report_reporter_comment_unique
  on report (reporter_id, comment_id)
  where comment_id is not null and request_id is not null;

create unique index report_reporter_member_unique
  on report (reporter_id, member_id)
  where member_id is not null and request_id is not null;

create unique index report_reporter_party_unique
  on report (reporter_id, party_id)
  where party_id is not null and request_id is not null;

create index report_notification_pending
  on report (created_at, id)
  where notification_status in ('PENDING', 'FAILED');
