# 로컬 뉴스 분야 임베딩 비교

로컬에서 실행 중인 AI 백엔드와 별도 터미널에서 아래 명령을 실행한다.

```powershell
uv run --script scripts/news-embedding/worker.py
```

최초 실행에서 [E5 다국어 모델의 ONNX 가중치와 토크나이저](https://huggingface.co/Xenova/multilingual-e5-small)를 고정 리비전으로 내려받는다. 임베딩 계산은 CPU에서 수행한다. 모델 API 키는 필요 없다.

로컬 Swagger(`http://127.0.0.1:18080/swagger-ui/index.html`)에서 `POST /api/v1/news/articles/{articleId}/compare-mapping`에 기존 기사 ID를 입력한다. 응답에는 저장된 Claude 요약·분야·연구실과 동일 기사의 임베딩 분야·유사도·연구실이 들어 있다. 기사 등록, 재분석, 목록, 상세는 기존 Claude 결과를 사용한다.

- 기사 제목과 본문을 모델의 512토큰 입력 범위로 나눠 매 구간을 임베딩하고 하나의 기사 벡터로 합친다.
- 등록된 모든 분야 이름을 벡터로 바꿔 코사인 유사도가 높은 순서로 최대 3개를 반환한다. 비교용 기준값은 0.80이며, 워커 실행 시 `--minimum-score`로 변경할 수 있다. 유사도는 정확도나 정답 확률로 해석하지 않는다.
- 첫 비교에서 분야 벡터를 생성하고 같은 분야 목록에 대해서는 워커 메모리의 벡터를 재사용한다. `catalogBuildMs`는 최초 생성 시간, `searchMs`는 기사 임베딩과 순위 계산 시간이다.
- 두 추천은 같은 연구실 연결과 가중치 정렬을 사용한다. 비교 요청에 기존 요약과 분류를 저장하는 단계는 없으며 Claude 호출도 발생하지 않는다.
