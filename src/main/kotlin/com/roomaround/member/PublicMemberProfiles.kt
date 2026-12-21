// 활성 회원의 공개 프로필을 회원 ID 집합으로 조회하는 모듈 경계를 정의한다.
package com.roomaround.member

import java.util.UUID

// 기존 공개 프로필 응답의 필드와 동일하며 저장된 기존 공개 이름을 보존한다.
data class PublicMemberProfile(
    val id: UUID,
    val nickname: String,
    val avatarUrl: String?,
)

interface PublicMemberProfiles {
    // 없는 회원과 비활성 회원은 결과에서 제외한다. 순서는 보장하지 않는다.
    fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile>
}
