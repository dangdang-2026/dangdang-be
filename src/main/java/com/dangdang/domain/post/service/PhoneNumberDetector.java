package com.dangdang.domain.post.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 글 본문·제목에서 전화번호를 찾아낸다 (올리기 전 확인 precheck의 PHONE 경고용, #226)
// 0으로 시작하는 9~11자리 번호(지역번호 02~0xx · 휴대폰 010 등)를 - . 공백 구분과 함께 잡는다
// 앞뒤가 숫자인 더 긴 숫자열 안(혈당 기록·날짜 등)은 걸러서 오탐을 줄인다
public final class PhoneNumberDetector {

    // precheck가 내는 종류 이름 (SystemReportService.REVIEW_REASONS의 키와 같아야 운영자 검토함에 들어감)
    public static final String KIND = "PHONE";

    // 0 + 1~2자리 + (구분) + 3~4자리 + (구분) + 4자리. 앞뒤에 숫자가 더 붙은 긴 수열은 제외
    private static final Pattern PHONE = Pattern.compile(
            "(?<!\\d)0\\d{1,2}[-.\\s]?\\d{3,4}[-.\\s]?\\d{4}(?!\\d)");

    private static final int MAX_MATCHES = 5;   // 한 글에서 너무 많이 잡히면 앞의 몇 개만

    private PhoneNumberDetector() {
    }

    // 제목·본문에서 찾은 전화번호(원문 그대로)를 중복 없이 돌려준다. 없으면 빈 목록
    public static List<String> findPhones(String title, String content) {
        Set<String> found = new LinkedHashSet<>();
        collect(title, found);
        collect(content, found);
        List<String> result = new ArrayList<>(found);
        return result.size() > MAX_MATCHES ? result.subList(0, MAX_MATCHES) : result;
    }

    private static void collect(String text, Set<String> into) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = PHONE.matcher(text);
        while (m.find()) {
            into.add(m.group());
        }
    }
}
