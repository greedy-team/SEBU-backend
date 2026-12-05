# 연구실 챗봇 로컬 비교 실행

실제 모델 호출은 로컬 환경 파일의 `SEBU_LLM_PROVIDER`를 따른다. 기본값은 `openai`이고 `OPENAI_API_KEY`와 `OPENAI_MODEL`을 사용한다. 비교하는 두 코드 버전에 동일한 공급자 어댑터를 적용하고 모델 ID와 평가 입력을 고정한다. 공급자별로 출력 디렉터리를 구분한다. 기존 Claude 전용 기준 버전을 어댑터 없이 재현할 때는 해당 시점(`72f4d0d`)의 평가 도구를 사용한다.

신규 30문항과 기대 ID는 SEBU-brain의 `assets/sebu-v2/evaluation/lab-chat-holdout-v2-30.json`이다. 예측기는 질문·기준 카드만 읽고 채점기가 허용 ID와 기대 상태를 읽는다. 각 실행에서 같은 DB 스냅샷과 모델을 사용한다.

| 도구 | 입력 인수(순서대로) | 출력 |
|---|---|---|
| `HoldoutRetrieval.java` | 공개 카탈로그 JSON, 고정 문항 JSON, 출력 JSON | 로컬 E5와 해당 버전의 키워드 검색을 실행한다. 질문을 동일 규칙으로 분해하므로 Claude가 생성한 검색어의 영향은 제외된다. 30문항을 모두 실행하되 연구 주제·유사 질문만 순위로 채점한다. |
| `TraceHoldout.java` | 로컬 환경 파일, 공개 카탈로그 JSON, 고정 문항 JSON, 출력 JSON | 전용 DB와 카탈로그 일치를 확인하고 `LabChatEngine.ask` 및 `verify`를 실행한다. 질문 해석, 후보 검색, 제안 ID, 검수 인용 ID와 최종 카드를 기록한다. 모델 사용 불가 또는 호출 제한이면 첫 실패까지 저장하고 중단한다. |
| `ReplayFilter.java` | 기존 모델 응답 디렉터리, 출력 디렉터리 | 입력 디렉터리의 `catalog.json`, `questions.json`, `live-01.json`~`live-30.json`을 읽어 해당 버전의 최종 필터를 다시 실행한다. 검색이나 모델을 재실행하지 않는다. |
| `score.mjs` | 신규 고정 문항, 카탈로그, 기준 검색 결과, 첫 수정 검색 결과, 최종 검색 결과, 기존 문항, 기준 리플레이 디렉터리, 최종 리플레이 디렉터리, 실제 호출 기준 결과, 실제 호출 최종 결과, 통합 결과 파일 | 단계별 결과를 JSON으로 저장한다. 실제 호출 결과가 30건 모두 유효해야 최종 오추천과 정답 누락을 집계한다. |

1. 기준 버전과 수정 버전을 별도 경로에서 각각 Gradle `classes`로 빌드한다. Java 21에서 같은 평가 도구를 각 버전의 main 클래스와 runtimeClasspath로 컴파일한다. 클래스 이름 앞에는 `com.sebu.backend.labchat.`을 붙인다. `HoldoutRetrieval`은 기준 커밋에 분야 집중 메서드가 없으면 기존의 기준 카드 전체를 그대로 전달한다.
2. 각 버전의 main 리소스와 라이브러리를 클래스패스에 포함한다. 검색은 루프백 E5 워커(18081), 실제 Claude 호출은 루프백 QA MySQL(13306)과 기존 로컬 프로필 환경 파일을 사용한다. 결과 파일명에 버전을 구분하고 환경 파일은 보관함에 복사하지 않는다.
3. 2026-12-04 실행의 공개 스냅샷과 기존 문항은 프로젝트 작업 폴더의 `output/sebu-v2-independent-30`, 기존 30개 모델 응답 완료본은 `output/sebu-v2-required-30/final`에 있다. 정확한 입력 SHA-256과 문항별 결과는 보관함의 `assets/sebu-v2/evaluation/lab-chat-holdout-v2-results.json`에서 확인한다. 카탈로그가 달라지면 같은 실험으로 합산하지 않는다.

### 11·12·23번 최종 검수 재현

고정 30문항 JSON에서 ID 11, 12, 23만 배열로 추린 파일을 세 번째 인수로 사용한다. 다섯 번째 인수에 SEBU Brain의 `assets/sebu-v2/evaluation/lab-chat-final-audit-replay-3.json`을 주면 해당 ID의 plan·answer·audit 응답을 재생한다. 로컬 QA DB와 검색·최종 검수·응답 직전 재확인은 그대로 실행하며, 기록이 없는 모델 단계에 도달하면 오류로 중단한다. 실제 모델을 새로 호출하는 비교 실행에서는 다섯 번째 인수를 생략한다. 기준 구현에서도 동일한 평가 도구를 사용한다.
