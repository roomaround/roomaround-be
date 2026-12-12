-- 회원과 테마를 기반으로 파티의 투표, 예약, 후기와 개인 기록을 저장한다.
create table region (
  code text primary key check (btrim(code) <> ''),
  parent_code text references region,
  check (parent_code <> code)
);

create table venue (
  id uuid primary key,
  name text not null check (btrim(name) <> ''),
  region_code text not null references region
);

create table theme (
  id uuid primary key,
  venue_id uuid not null references venue,
  name text not null check (btrim(name) <> '')
);

create table member_account (
  id uuid primary key,
  nickname text not null unique check (btrim(nickname) <> ''),
  avatar text
);

create table social_identity (
  provider text not null check (btrim(provider) <> ''),
  subject text not null check (btrim(subject) <> ''),
  member_id uuid not null references member_account,
  primary key (provider, subject)
);

create table consent (
  id bigint generated always as identity primary key,
  member_id uuid not null references member_account,
  policy text not null,
  version text not null,
  channel text,
  granted boolean not null,
  recorded_at timestamptz not null default clock_timestamp()
);

create table preference (
  member_id uuid primary key references member_account,
  genres text[] not null,
  difficulties text[] not null,
  fear text not null
);

create table preferred_region (
  member_id uuid not null references preference,
  region_code text not null references region,
  primary key (member_id, region_code)
);

create table bookmark (
  member_id uuid not null references member_account,
  theme_id uuid not null references theme,
  primary key (member_id, theme_id)
);

create table party (
  id uuid primary key,
  owner_id uuid not null references member_account,
  capacity integer not null check (capacity > 0)
);

create table participant (
  party_id uuid not null references party,
  member_id uuid not null references member_account,
  primary key (party_id, member_id)
);

alter table party add constraint party_owner_is_participant
  foreign key (id, owner_id) references participant deferrable initially deferred;

create table invitation (
  id uuid primary key,
  party_id uuid not null references party,
  recipient_id uuid not null references member_account,
  reply text check (reply in ('ACCEPTED', 'DECLINED'))
);
create unique index pending_invitation on invitation (party_id, recipient_id) where reply is null;

create table party_message (
  id bigint generated always as identity primary key,
  party_id uuid not null,
  author_id uuid not null,
  body text not null check (btrim(body) <> ''),
  foreign key (party_id, author_id) references participant
);

create table recommendation (
  id uuid primary key,
  party_id uuid not null references party,
  revision bigint generated always as identity,
  unique (party_id, id)
);
create index latest_round on recommendation (party_id, revision desc);

create table candidate (
  round_id uuid not null references recommendation,
  theme_id uuid not null references theme,
  primary key (round_id, theme_id)
);

create table poll (
  round_id uuid primary key,
  party_id uuid not null unique,
  started_at timestamptz not null,
  status text not null check (status in ('VOTING', 'INVALID', 'TIE', 'SELECTED')),
  foreign key (party_id, round_id) references recommendation (party_id, id),
  unique (party_id, round_id)
);

create table elector (
  party_id uuid not null,
  round_id uuid not null,
  member_id uuid not null,
  primary key (round_id, member_id),
  foreign key (party_id, round_id) references poll (party_id, round_id),
  foreign key (party_id, member_id) references participant
);

create table ballot (
  round_id uuid not null,
  member_id uuid not null,
  theme_id uuid not null,
  primary key (round_id, member_id),
  foreign key (round_id, member_id) references elector,
  foreign key (round_id, theme_id) references candidate
);

create table selection (
  party_id uuid primary key,
  round_id uuid not null,
  theme_id uuid not null,
  foreign key (party_id, round_id) references poll (party_id, round_id),
  foreign key (round_id, theme_id) references candidate,
  unique (party_id, theme_id)
);

create table booking (
  party_id uuid primary key references selection,
  confirmed_by uuid not null,
  venue_name text not null check (btrim(venue_name) <> ''),
  scheduled_at timestamptz not null,
  headcount integer check (headcount > 0),
  foreign key (party_id, confirmed_by) references participant
);

create table notification (
  recipient_id uuid not null references member_account,
  invitation_id uuid not null references invitation,
  kind text not null check (kind in ('INVITED', 'ACCEPTED', 'DECLINED')),
  read_at timestamptz,
  primary key (recipient_id, invitation_id, kind)
);

create table post (
  id uuid primary key,
  author_id uuid not null references member_account,
  request_id uuid not null,
  title text not null check (btrim(title) <> ''),
  body text not null check (btrim(body) <> ''),
  unique (author_id, request_id),
  unique (id, author_id)
);

create table review (
  post_id uuid primary key,
  author_id uuid not null,
  party_id uuid not null references booking,
  theme_id uuid not null,
  foreign key (post_id, author_id) references post (id, author_id),
  foreign key (party_id, author_id) references participant,
  foreign key (party_id, theme_id) references selection (party_id, theme_id)
);
create index reviews_by_theme on review (theme_id);
create index reviews_by_author on review (author_id, party_id);

create table post_comment (
  id bigint generated always as identity primary key,
  author_id uuid not null references member_account,
  post_id uuid not null references post,
  body text not null check (btrim(body) <> '')
);

create table report (
  id bigint generated always as identity primary key,
  reporter_id uuid not null references member_account,
  post_id uuid references post,
  member_id uuid references member_account,
  reason text not null check (btrim(reason) <> ''),
  check (num_nonnulls(post_id, member_id) = 1)
);

create table play_record (
  id uuid primary key,
  member_id uuid not null references member_account,
  party_id uuid references booking,
  venue_name text not null check (btrim(venue_name) <> ''),
  played_at timestamptz not null,
  headcount integer check (headcount > 0),
  elapsed_seconds integer not null check (elapsed_seconds >= 0),
  remaining_seconds integer not null check (remaining_seconds >= 0),
  hints integer not null check (hints >= 0),
  foreign key (party_id, member_id) references participant
);
create index records_by_owner on play_record (member_id, played_at desc);
