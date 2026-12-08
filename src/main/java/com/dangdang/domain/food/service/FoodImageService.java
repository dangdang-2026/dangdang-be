package com.dangdang.domain.food.service;

import com.dangdang.domain.food.dto.response.FoodImageAnalysisResponse;
import com.dangdang.domain.food.dto.response.FoodResponse;
import com.dangdang.domain.food.exception.FoodErrorCode;
import com.dangdang.domain.food.infra.FoodImageClient;
import com.dangdang.domain.user.enums.ConsentType;
import com.dangdang.domain.user.service.ConsentService;
import com.dangdang.global.exception.CustomException;
import com.dangdang.global.exception.GlobalErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

// 음식 사진 AI 분석: AI 서버에서 후보를 받고, 후보 이름을 식약처 음식(foods)과 맞춤
// DB에 쓰지 않아서 @Transactional 이 필요 없음
// 사진은 저장하지도, 로그에 남기지도 않음. 업로드도 디스크 임시 파일 없이 메모리에서만 처리함 (multipart file-size-threshold 10MB)
@Slf4j
@Service
@RequiredArgsConstructor
public class FoodImageService {

    static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;   // AI 서버가 받는 최대 크기 10MB
    static final double MIN_CONFIDENCE = 0.7;                // 통째 사진: 1등이 이보다 낮으면 「이름으로 적기」 (명세 2026-11-14 기준)
    static final double MIN_CONFIDENCE_CROP = 0.45;          // 잘린 그릇: 잘라서 분류하면 확신도가 낮게 나와(dangdang-ai) 더 낮은 기준 (#247)
    private static final int MAX_CANDIDATES = 3;             // 돌려줄 후보 수
    private static final int FOODS_PER_CANDIDATE = 3;        // 후보 하나에 붙일 식약처 음식 수
    static final int MAX_ITEMS = 6;                           // 한상 사진에서 돌려줄 최대 음식 수 (AI 순서대로 앞에서부터)
    private static final double BOX_SLACK = 0.001;            // 위치 비율의 소수 오차 (x + width가 1.0000001처럼 살짝 넘는 것)
    private static final int MAX_LOGGED_BODY = 300;          // AI 오류 응답 본문을 로그에 남길 최대 글자 수

    private final FoodImageClient foodImageClient;
    private final FoodService foodService;
    private final ConsentService consentService;
    private final FoodSimilarService foodSimilarService;

    public FoodImageAnalysisResponse analyze(Long userId, MultipartFile image) {
        // 사진 AI 분석에 동의(AI_PHOTO, 선택 동의)하지 않았으면 사진을 AI 서버로 아예 보내지 않음
        if (!consentService.isGranted(userId, ConsentType.AI_PHOTO)) {
            throw new CustomException(FoodErrorCode.PHOTO_CONSENT_REQUIRED);
        }
        if (image == null || image.isEmpty()) {
            throw new CustomException(FoodErrorCode.IMAGE_REQUIRED);
        }
        // multipart 설정(max-file-size)에서 먼저 막히지만, 설정이 바뀌어도 AI 서버 한도를 넘기지 않게 한 번 더 봄
        if (image.getSize() > MAX_IMAGE_BYTES) {
            throw new MaxUploadSizeExceededException(MAX_IMAGE_BYTES);
        }

        String requestId = UUID.randomUUID().toString();   // AI 서버 로그와 맞춰 보는 번호
        FoodImageClient.Result result;
        try {
            result = foodImageClient.candidates(requestId, image.getBytes(), image.getContentType());
        } catch (IOException e) {   // 업로드된 사진을 못 읽음 (서버 쪽 문제) → 다른 실패처럼 「이름으로 적기」
            log.warn("[FoodImage] 사진 읽기 실패 - 이름으로 적기 requestId={}: {}", requestId, e.getClass().getSimpleName());
            return FoodImageAnalysisResponse.fallbackToName();
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {   // 사진으로 열 수 없는 파일 (HEIC 포함)
                throw new CustomException(FoodErrorCode.NOT_AN_IMAGE);
            }
            if (e.getStatusCode() == HttpStatus.CONTENT_TOO_LARGE) {   // AI 서버 한도가 우리보다 작아진 경우
                log.error("[FoodImage] AI 서버 용량 초과 requestId={} - BE·AI 한도가 어긋남", requestId);
                throw new CustomException(GlobalErrorCode.PAYLOAD_TOO_LARGE);
            }
            // 401(토큰)·422(요청 형식) 등은 사용자 문제가 아니라 BE↔AI 약속이 어긋난 것 → 알아챌 수 있게 error + 응답 본문
            log.error("[FoodImage] AI 서버 요청 거절 - 이름으로 적기 requestId={} status={} body={}",
                    requestId, e.getStatusCode(), truncate(e.getResponseBodyAsString()));
            return FoodImageAnalysisResponse.fallbackToName();
        } catch (RestClientException e) {   // 503(모델 없음)·연결 실패·시간 초과
            log.warn("[FoodImage] AI 서버 실패 - 이름으로 적기 requestId={}: {}", requestId, e.getClass().getSimpleName());
            return FoodImageAnalysisResponse.fallbackToName();
        }

        // 한상 사진(F-13): AI가 음식마다 위치를 줬으면 그걸 쓰고, 아직 안 줬으면(예전 계약) 사진 전체를 음식 하나로 봄
        // 빈 값을 먼저 걸러 낸 뒤 판단 → items가 [null]이나 위치·후보가 둘 다 없는 [{}]뿐이어도 예전 candidates로 처리
        List<FoodImageClient.Item> aiItems = result == null || result.items() == null
                ? List.of()
                : topItems(result.items().stream().filter(FoodImageService::hasContent).toList());
        if (aiItems.isEmpty()) {
            aiItems = List.of(new FoodImageClient.Item(null, result == null ? null : result.candidates()));
        }

        // 같은 이름은 한 번만 검색 (한상이면 음식 6개 × 후보 3개라 겹치는 이름이 많음)
        Map<String, List<FoodResponse>> searched = new HashMap<>();
        // 음식이 2개 이상일 때만 AI가 그릇을 잘라 분류함. 1개면 위치(box)가 있어도 후보는 사진 전체 분류 (dangdang-ai router.analyze, #270)
        boolean cropped = aiItems.size() >= 2;
        List<FoodImageAnalysisResponse.Item> items = aiItems.stream().map(i -> toItem(i, cropped, searched)).toList();
        FoodImageAnalysisResponse response = FoodImageAnalysisResponse.of(items);
        // 음식마다 확신이 다 낮아도 사진 전체 후보 1등이 기준 이상이면 예전 칸(fallback·candidates)은 그걸로 채움
        // (잘라 낸 그릇보다 사진 전체 분류가 더 잘 맞는 편 — dangdang-ai #40. items는 음식마다 판단 그대로)
        if (response.fallback() && result != null) {
            FoodImageAnalysisResponse.Item whole = toItem(new FoodImageClient.Item(null, result.candidates()), false, searched);
            if (!whole.fallback()) {
                response = new FoodImageAnalysisResponse(false, whole.candidates(), items);
            }
        }
        if (response.fallback()) {
            log.info("[FoodImage] 사용자: {}, 확신 낮음 - 이름으로 적기 requestId={}", userId, requestId);
        } else {
            log.info("[FoodImage] 사용자: {}, 음식 {}개 requestId={}", userId, items.size(), requestId);
        }
        return response;
    }

    // 사진 속 음식 하나 → 후보를 정리하고, 1등 확신도가 낮으면 이 음식만 「이름으로 적기」
    // AI 이름(AI Hub)으로 음식 검색을 그대로 씀 → 이름이 똑같은 음식이 맨 앞, 그다음 가정식·외식 순
    // cropped = AI가 이 음식을 잘라서 분류했는지 (음식이 2개 이상)
    private FoodImageAnalysisResponse.Item toItem(FoodImageClient.Item aiItem, boolean cropped,
                                                  Map<String, List<FoodResponse>> searched) {
        FoodImageAnalysisResponse.Box box = cleanBox(aiItem.box());
        List<FoodImageClient.Candidate> candidates = cleanUp(aiItem.candidates());
        // 잘린 그릇은 통째 사진보다 확신도가 낮게 나와서 더 낮은 기준으로 본다 (#247)
        // 위치(box) 유무로 고르지 않음 — AI는 그릇이 1개면 위치를 붙이지만 후보는 사진 전체 분류라 통째 기준(0.7) (#270)
        double minConfidence = cropped ? MIN_CONFIDENCE_CROP : MIN_CONFIDENCE;
        if (candidates.isEmpty() || candidates.get(0).confidence() < minConfidence) {
            return FoodImageAnalysisResponse.Item.of(box, true, List.of());
        }
        return FoodImageAnalysisResponse.Item.of(box, false, candidates.stream()
                // 식약처는 AI가 알려 준 이름(searchName)으로 찾는다 (계란찜 → 달걀찜). 화면에 보일 이름은 AI 이름 그대로
                .map(c -> new FoodImageAnalysisResponse.Candidate(c.name(), c.confidence(), foodsFor(c, searched)))
                .toList());
    }

    // 찾을 이름으로 0건이면 AI 이름으로 한 번 더 (AI 대응표에 오타가 들어가도 빈 칸이 되지 않게, PR #179 리뷰)
    // 그래도 0건이면 이름 뜻이 가까운 음식 (임베딩, #185)
    // 같은 이름은 한 번만 검색 (searched에 이름별로 남김. 뜻 검색은 글자 검색과 섞이지 않게 키 앞에 similar:)
    private List<FoodResponse> foodsFor(FoodImageClient.Candidate c, Map<String, List<FoodResponse>> searched) {
        List<FoodResponse> foods = search(c.nameToSearch(), searched);
        if (foods.isEmpty() && !c.nameToSearch().equals(c.name())) {
            foods = search(c.name(), searched);
        }
        if (foods.isEmpty()) {
            foods = searched.computeIfAbsent("similar:" + c.nameToSearch(),
                    n -> foodSimilarService.similar(c.nameToSearch(), FOODS_PER_CANDIDATE));
        }
        return foods;
    }

    private List<FoodResponse> search(String name, Map<String, List<FoodResponse>> searched) {
        return searched.computeIfAbsent(name, n -> foodService.search(n, 0, FOODS_PER_CANDIDATE).items());
    }

    // 음식이 6개보다 많으면 1등 확신도가 높은 6개를 남김 (AI가 보낸 순서대로 자르면 확신 높은 음식이 빠질 수 있어서)
    // 남긴 음식은 AI가 보낸 순서 그대로 둠 (화면의 번호가 사진 위치 순서와 맞게)
    private static List<FoodImageClient.Item> topItems(List<FoodImageClient.Item> items) {
        if (items.size() <= MAX_ITEMS) {
            return items;
        }
        // 순서 번호로 고름 (위치·후보가 똑같은 음식이 여러 개면 값으로 비교할 때 같은 것으로 취급돼서)
        Set<Integer> keep = new HashSet<>(IntStream.range(0, items.size()).boxed()
                .sorted(Comparator.comparingDouble((Integer i) -> topConfidence(items.get(i))).reversed())
                .limit(MAX_ITEMS)
                .toList());
        return IntStream.range(0, items.size()).filter(keep::contains).mapToObj(items::get).toList();
    }

    // 위치나 후보 중 하나라도 있는 음식만 (null이나 {}처럼 빈 음식은 뺌)
    private static boolean hasContent(FoodImageClient.Item item) {
        return item != null
                && (item.box() != null || (item.candidates() != null && !item.candidates().isEmpty()));
    }

    // 이 음식의 1등 확신도 — cleanUp과 같은 기준(이름이 있고 0~1)으로 고른 후보만 셈. 남는 후보가 없으면 0
    // (이름 없는 후보의 높은 점수로 뽑혔다가 cleanUp에서 다 빠져 「이름으로 적기」가 되는 일이 없게)
    private static double topConfidence(FoodImageClient.Item item) {
        if (item.candidates() == null) {
            return 0;
        }
        return item.candidates().stream()
                .filter(FoodImageService::isValidCandidate)
                .mapToDouble(FoodImageClient.Candidate::confidence)
                .max().orElse(0);
    }

    // 후보로 쓸 수 있는지: 이름이 있고 확신도가 0~1 (topConfidence·cleanUp이 같이 씀)
    private static boolean isValidCandidate(FoodImageClient.Candidate c) {
        return c != null && c.name() != null && !c.name().isBlank()
                && Double.isFinite(c.confidence()) && c.confidence() >= 0 && c.confidence() <= 1;
    }

    // 위치도 그대로 믿지 않음: 빈 값이거나 숫자가 아니거나 0~1 밖이거나 넓이가 0이면 위치 없음(null)으로 → 화면은 표시만 안 함
    private static FoodImageAnalysisResponse.Box cleanBox(FoodImageClient.Box b) {
        if (b == null || b.x() == null || b.y() == null || b.width() == null || b.height() == null) {
            return null;
        }
        double[] v = {b.x(), b.y(), b.width(), b.height()};
        for (double d : v) {
            if (!Double.isFinite(d) || d < 0 || d > 1) {
                return null;
            }
        }
        if (b.width() <= 0 || b.height() <= 0 || b.x() + b.width() > 1 + BOX_SLACK || b.y() + b.height() > 1 + BOX_SLACK) {
            return null;
        }
        // 소수 오차로 오른쪽·아래쪽 끝이 1을 살짝 넘으면 사진 경계(1)에 맞게 줄임. 줄인 뒤 넓이가 0이면 위치 없음
        double width = Math.min(b.width(), 1 - b.x());
        double height = Math.min(b.height(), 1 - b.y());
        if (width <= 0 || height <= 0) {
            return null;
        }
        return new FoodImageAnalysisResponse.Box(b.x(), b.y(), width, height);
    }

    // AI 응답을 그대로 믿지 않음: 이름이 비었거나 확신도가 0~1 밖(퍼센트 45, NaN 등)인 후보는 빼고,
    // 확신도 높은 순으로 다시 세운 뒤 3개까지만
    // (명세상 AI가 정렬된 3개를 주지만, AI 서버가 바뀌어도 500이나 엉뚱한 판단이 나지 않게)
    private List<FoodImageClient.Candidate> cleanUp(List<FoodImageClient.Candidate> raw) {
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(FoodImageService::isValidCandidate)
                .sorted(Comparator.comparingDouble(FoodImageClient.Candidate::confidence).reversed())
                .limit(MAX_CANDIDATES)
                .toList();
    }

    private String truncate(String s) {
        if (s == null) return "";
        return s.length() <= MAX_LOGGED_BODY ? s : s.substring(0, MAX_LOGGED_BODY) + "...";
    }
}
