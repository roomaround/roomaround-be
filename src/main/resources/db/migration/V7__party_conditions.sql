-- 기존 파티를 보존하고 생성 시 입력과 현재 조건을 분리한다.
alter table party
    add column name text not null default '파티' check (char_length(name) between 1 and 20),
    add column intro text not null default '' check (char_length(intro) <= 60),
    add column regions text[] not null default '{}',
    add column genres text[] not null default '{}',
    add column difficulties text[] not null default '{}',
    add column created_at timestamptz not null default transaction_timestamp();

create table party_creation (
    creator_id uuid not null references member_account,
    request_id uuid not null,
    party_id uuid not null unique references party deferrable initially deferred,
    original_input jsonb not null,
    primary key (creator_id, request_id)
);

alter table recommendation add column invalidated boolean not null default false;
create index participant_by_member on participant(member_id, party_id);
