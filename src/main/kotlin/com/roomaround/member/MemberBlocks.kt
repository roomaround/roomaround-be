// 회원 간 차단 등록·해제, 내 차단 목록 조회와 양방향 차단 조회의 모듈 경계를 정의한다.
package com.roomaround.member

import com.roomaround.api.CursorPage

class SelfBlockNotAllowed : RuntimeException("본인은 차단할 수 없습니다.")

class BlockedMemberMissing : RuntimeException("차단 대상 회원을 찾을 수 없습니다.")

interface MemberBlocks {
    fun block(
        blocker: MemberId,
        target: MemberId,
    )

    fun unblock(
        blocker: MemberId,
        target: MemberId,
    )

    fun blockedMembers(
        blocker: MemberId,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PublicMemberProfile>

    fun isBlockedBetween(
        first: MemberId,
        second: MemberId,
    ): Boolean

    fun blockedRelations(member: MemberId): Set<MemberId>

    fun blockedRelationsAmong(
        member: MemberId,
        candidates: Set<MemberId>,
    ): Set<MemberId>
}
