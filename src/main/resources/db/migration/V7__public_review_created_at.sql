-- 기존 게시글은 작성 시각을 미확인 상태로 보존하고 이후 게시글의 실제 생성 시각을 저장한다.
alter table post add column created_at timestamptz;
alter table post alter column created_at set default clock_timestamp();

-- 공개 후기의 집계와 페이지가 회원 모듈의 활성 공개 프로필 범위를 공유한다.
create view public_member_profile with (security_invoker = true) as
select id, nickname, avatar as avatar_url
from member_account
where auth_status = 'ACTIVE';
