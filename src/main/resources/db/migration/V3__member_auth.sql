-- 회원 권한을 가입 진행, 외부 신원 검증과 기기별 로그인 세션으로 구분한다.
alter table member_account
    add column email text,
    add column auth_status text not null default 'PENDING'
        check (auth_status in ('PENDING', 'ACTIVE', 'BLOCKED', 'WITHDRAWN')),
    add constraint active_email_required check (auth_status <> 'ACTIVE' or nullif(btrim(email), '') is not null);

create table login_attempt (
    id uuid primary key,
    provider text not null,
    platform text not null,
    audience text not null,
    nonce_hash text not null,
    expires_at timestamptz not null default (clock_timestamp() + interval '5 minutes')
);

create table signup (
    provider text not null,
    subject text not null,
    token_hash text not null unique,
    verified_email text,
    pending_email text,
    code_hash text,
    code_expires_at timestamptz,
    failures int not null default 0,
    expires_at timestamptz not null default (clock_timestamp() + interval '15 minutes'),
    primary key (provider, subject)
);

create table apple_grant (
    subject text primary key,
    encrypted_token bytea not null,
    expires_at timestamptz
);

create table login_session (
    id uuid primary key,
    member_id uuid not null references member_account,
    access_hash text not null unique,
    access_until timestamptz not null,
    expires_at timestamptz not null,
    revoked boolean not null default false
);

create index session_member on login_session(member_id);

create table refresh_token (
    token_hash text primary key,
    session_id uuid not null references login_session on delete cascade,
    consumed boolean not null default false
);

create index refresh_session on refresh_token(session_id);

create table auth_quota (
    bucket text primary key,
    hits int not null,
    expires_at timestamptz not null
);

create index login_attempt_expiry on login_attempt(expires_at);
create index signup_expiry on signup(expires_at);
create index session_expiry on login_session(expires_at);
create index quota_expiry on auth_quota(expires_at);

-- 차단 해제 후에도 이전 기기의 세션이 복구되지 않도록 상태 변경과 함께 폐기한다.
create function revoke_member_sessions() returns trigger language plpgsql as $$
begin
    update login_session set revoked=true where member_id=new.id and not revoked;
    return new;
end;
$$;

create trigger revoke_on_deactivation after update of auth_status on member_account
    for each row when (old.auth_status = 'ACTIVE' and new.auth_status <> 'ACTIVE')
    execute function revoke_member_sessions();
