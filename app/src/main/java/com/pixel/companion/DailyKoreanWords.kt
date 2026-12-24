package com.pixel.companion

/** Built-in offline TOPIK II Level 3 daily and workplace Korean vocabulary seed. */
data class KoreanWordSeed(
    val wordKr: String,
    val romanization: String,
    val meaningEnNe: String,
    val exampleKr: String
)

object DailyKoreanCurriculum {
    val words: List<KoreanWordSeed> = listOf(
        KoreanWordSeed("일정", "il-jeong", "schedule / itinerary (कार्यतालिका)", "오늘 일정이 어떻게 되나요?"),
        KoreanWordSeed("확인하다", "hwa-gin-ha-da", "to check / confirm (जाँच गर्नु / पुष्टि गर्नु)", "이메일을 먼저 확인해 주세요."),
        KoreanWordSeed("회의", "hoe-ui", "meeting (बैठक)", "오후 두 시에 팀 회의가 있어요."),
        KoreanWordSeed("준비하다", "jun-bi-ha-da", "to prepare (तयारी गर्नु)", "내일 발표를 열심히 준비하고 있어요."),
        KoreanWordSeed("보고서", "bo-go-seo", "report (प्रतिवेदन)", "보고서는 금요일까지 보내면 돼요."),
        KoreanWordSeed("마감", "ma-gam", "deadline (समयसीमा)", "이 프로젝트 마감일이 다음 주예요."),
        KoreanWordSeed("연락하다", "yeol-lak-ha-da", "to contact (सम्पर्क गर्नु)", "도착하면 바로 연락해 주세요."),
        KoreanWordSeed("결정하다", "gyeol-jeong-ha-da", "to decide (निर्णय गर्नु)", "아직 날짜를 결정하지 못했어요."),
        KoreanWordSeed("경험", "gyeong-heom", "experience (अनुभव)", "한국에서 일한 경험이 도움이 됐어요."),
        KoreanWordSeed("설명하다", "seol-myeong-ha-da", "to explain (व्याख्या गर्नु)", "다시 한번 천천히 설명해 주세요."),
        KoreanWordSeed("이해하다", "i-hae-ha-da", "to understand (बुझ्नु)", "말씀하신 내용을 잘 이해했어요."),
        KoreanWordSeed("약속", "yak-sok", "promise / appointment (वाचा / भेटघाट)", "저녁에 친구와 약속이 있어요."),
        KoreanWordSeed("도움", "do-um", "help / assistance (सहयोग)", "항상 많은 도움을 주셔서 감사합니다."),
        KoreanWordSeed("문제", "mun-je", "problem / issue (समस्या)", "무슨 문제가 생기면 말씀하세요."),
        KoreanWordSeed("해결하다", "hae-gyeol-ha-da", "to solve / resolve (समाधान गर्नु)", "함께 이야기하면 쉽게 해결할 수 있어요."),
        KoreanWordSeed("변경하다", "byeon-gyeong-ha-da", "to change / modify (परिवर्तन गर्नु)", "예약 시간을 변경하고 싶어요."),
        KoreanWordSeed("예약하다", "ye-yak-ha-da", "to reserve / book (आरक्षण गर्नु)", "식당을 미리 예약해 두었어요."),
        KoreanWordSeed("출근하다", "chul-geun-ha-da", "to go to work (काममा जानु)", "매일 아침 여덟 시에 출근해요."),
        KoreanWordSeed("퇴근하다", "toe-geun-ha-da", "to leave work (कामबाट फर्कनु)", "오늘은 정시에 퇴근할 수 있을 것 같아요."),
        KoreanWordSeed("휴식", "hyu-sik", "rest / break (विश्राम)", "잠깐 휴식을 취하고 다시 시작해요."),
        KoreanWordSeed("집중하다", "jip-jung-ha-da", "to focus / concentrate (ध्यान केन्द्रित गर्नु)", "지금은 공부에 집중해야 해요."),
        KoreanWordSeed("기대하다", "gi-dae-ha-da", "to look forward to / expect (अपेक्षा गर्नु)", "다음 주 여행을 정말 기대하고 있어요."),
        KoreanWordSeed("건강", "geon-gang", "health (स्वास्थ्य)", "날씨가 추우니까 건강 조심하세요."),
        KoreanWordSeed("습관", "seup-gwan", "habit (बानी)", "아침에 물을 마시는 습관이 좋아요."),
        KoreanWordSeed("노력하다", "no-ryeok-ha-da", "to make an effort / try (प्रयास गर्नु)", "한국어를 잘하려고 매일 노력해요."),
        KoreanWordSeed("결과", "gyeol-gwa", "result / outcome (नतिजा)", "시험 결과가 다음 주에 나와요."),
        KoreanWordSeed("성공하다", "seong-gong-ha-da", "to succeed (सफल हुनु)", "끝까지 포기하지 않으면 성공할 수 있어요."),
        KoreanWordSeed("실수", "sil-su", "mistake (गल्ती)", "누구나 실수를 할 수 있으니까 괜찮아요."),
        KoreanWordSeed("추천하다", "chu-cheon-ha-da", "to recommend (सिफारिस गर्नु)", "근처 맛집을 추천해 줄 수 있어요?"),
        KoreanWordSeed("비교하다", "bi-gyo-ha-da", "to compare (तुलना गर्नु)", "두 제품의 가격을 비교해 봤어요."),
        KoreanWordSeed("선택하다", "seon-taek-ha-da", "to choose / select (छनोट गर्नु)", "마음에 드는 색깔을 선택하세요."),
        KoreanWordSeed("정보", "jeong-bo", "information (जानकारी)", "유용한 정보를 공유해 주셔서 고마워요."),
        KoreanWordSeed("목표", "mok-pyo", "goal / target (लक्ष्य)", "올해 제 목표는 토픽 삼 급 합격이에요."),
        KoreanWordSeed("계획", "gye-hoek", "plan (योजना)", "주말에 특별한 계획이 있나요?"),
        KoreanWordSeed("환경", "hwan-gyeong", "environment (वातावरण)", "일하기 좋은 환경이 정말 중요해요."),
        KoreanWordSeed("협력하다", "hyeop-ryeok-ha-da", "to cooperate / collaborate (सहकार्य गर्नु)", "다른 팀과 협력해서 일을 마쳤어요.")
    )

    /** Deterministic pick by day index so each local date maps cleanly to one word. */
    fun forDayIndex(dayIndex: Long): KoreanWordSeed {
        val idx = ((dayIndex % words.size) + words.size).toInt() % words.size
        return words[idx]
    }
}
