-- 회원 탈퇴 멱등 요청 기록과 애플 연결 해제 재시도 격리 상태를 저장한다.
create table member_withdrawal (
  member_id uuid primary key references member_account(id),
  request_id uuid not null,
  withdrawn_at timestamptz not null default clock_timestamp(),
  unique (member_id, request_id)
);

create table apple_revocation (
  member_id uuid primary key references member_withdrawal(member_id),
  subject text not null check (btrim(subject) <> ''),
  encrypted_token bytea,
  status text not null default 'PENDING'
    check (status in ('PENDING', 'REVOKING', 'REVOKED', 'FAILED')),
  attempts integer not null default 0 check (attempts >= 0),
  last_error_code text,
  created_at timestamptz not null default clock_timestamp(),
  updated_at timestamptz not null default clock_timestamp(),
  revoked_at timestamptz,
  check (status = 'REVOKED' or encrypted_token is not null),
  check ((status = 'REVOKED') = (revoked_at is not null))
);

create index apple_revocation_retryable
  on apple_revocation (updated_at, member_id)
  where status in ('PENDING', 'FAILED');
