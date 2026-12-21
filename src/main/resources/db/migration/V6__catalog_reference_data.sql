-- 기존 지점과 테마 식별자를 유지하면서 확인된 기준 데이터 속성을 추가한다.
alter table region add column name text check (btrim(name) <> '');

alter table venue
    add column address text check (btrim(address) <> ''),
    add column booking_url text,
    add column source_url text,
    add column verified_at timestamptz,
    add check (num_nonnulls(source_url, verified_at) in (0, 2));

alter table theme
    add column description text,
    add column image_url text,
    add column genres text[] not null default '{}',
    add column difficulty text check (btrim(difficulty) <> ''),
    add column fear smallint check (fear between 1 and 3),
    add column min_players integer check (min_players > 0),
    add column max_players integer check (max_players > 0),
    add column source_url text,
    add column verified_at timestamptz,
    add check (num_nonnulls(min_players, max_players) in (0, 2) and min_players <= max_players),
    add check (num_nonnulls(source_url, verified_at) in (0, 2));
