// 비공개 플레이 기록 생성, 조회, 수정과 삭제의 업무 오류를 정의한다.
package com.roomaround.play

class InvalidPerformance : IllegalArgumentException()

class FuturePlayTime : IllegalArgumentException()

class PlayRecordMissing : NoSuchElementException()

class PlayRecordNotFinished : IllegalStateException()

class PlayRecordAlreadyExists : IllegalStateException()

class PossibleDuplicateRecord : IllegalStateException()

class PlayRecordConflict : IllegalStateException()
