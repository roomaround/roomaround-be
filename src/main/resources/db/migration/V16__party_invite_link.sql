-- 파티 초대 링크를 토큰 원문 대신 해시로 저장하고 만료 시각을 관리한다.
create table party_invite_link (
  id uuid primary key,
  party_id uuid not null references party,
  created_by uuid not null references member_account,
  token_hash text not null unique check (btrim(token_hash) <> ''),
  expires_at timestamptz not null,
  created_at timestamptz not null default clock_timestamp()
);

create index party_invite_link_by_party on party_invite_link (party_id, created_at desc);
