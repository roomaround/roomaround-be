// 예약 확정, 변경, 취소와 개인 종료 확인의 업무 오류를 정의한다.
package com.roomaround.party

class InvalidBookingVenue : IllegalArgumentException()

class InvalidBookingHeadcount : IllegalArgumentException()

class BookingHeadcountMismatch : IllegalArgumentException()

class BookingRequestReused : IllegalStateException()

class StaleBooking : IllegalStateException()
