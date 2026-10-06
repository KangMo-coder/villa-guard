# 문 앞 침입 시도 감지 베이스라인

AIHub '주거 및 공용 공간 내 이상행동 영상' 라벨(JSON)의 관절 좌표만으로 학습합니다. 원본 영상은 필요 없습니다.

## 설치

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install --no-cache-dir numpy
# GPU(NVIDIA)가 있으면 CUDA 버전 torch. 드라이버가 오래됐으면 cu130 대신 cu126
pip install --no-cache-dir torch --index-url https://download.pytorch.org/whl/cu126
# GPU가 없으면: pip install torch
python -c "import torch; print(torch.cuda.is_available())"
```

## 실행

```powershell
# 1) 전처리: 라벨 zip → 학습 데이터 (CPU, 몇 분). 주거침입-문(C021)은 TL11~15, VL11~15에만 있음
python prepare_door_dataset.py --root "<AIHub 데이터 폴더>\01.데이터" --out data_door

# 2) 학습 + 평가 (RTX 2080 Ti 기준 약 1.5분, CPU는 약 90분)
python train_baseline.py --data data_door --epochs 20 --seed 0

# 3) 경보 규칙을 이벤트 단위로 평가 (재학습 없음)
python eval_alarm.py --run runs\<시각>
python eval_alarm.py --run runs\<시각> --sweep     # val에서 임계값·연속 구간 수 비교
```

결과는 `runs\<시각>\`에 저장됩니다 (`best.pt`, `report.txt`, `report.json`, `events_test.csv`, `missed_test.csv`). `data_door/`와 `runs/`는 커밋하지 않습니다.

## 설계 요약

| 항목 | 내용 |
|---|---|
| 입력 | 약 3.2초 구간(15fps × 48프레임) × 관절 15개 + 도어락 위치 × (x, y, 신뢰도) |
| 출력 | 정상 / 전조(문 앞 서성거림 등) / 침입 시도(문 오픈 시도·발로 차기 등) |
| 분할 | 건물 단위 70/15/15 (건물 25곳, 분할 간 중복 없음), 분할마다 야간 비율을 맞춤 |
| 모델 | 2층 양방향 GRU (파라미터 57만 개) |
| 평가 | 클래스별 P/R/F1, macro-F1, 침입 시도 PR-AUC, 주간/야간, 이벤트 단위 경보 시뮬레이션 |

## 결과 (test 건물 4곳, seed 3개 평균 ± 표준편차)

| 지표 | 값 |
|---|---|
| macro-F1 | 0.802 ± 0.010 |
| 침입 시도 F1 | 0.930 ± 0.003 |
| 침입 시도 PR-AUC | 0.970 ± 0.007 |
| 경보 (확률 ≥ 0.7, 5구간 연속, seed 0) | 122클립 중 116개 탐지, 지연 중앙값 7.5초, 정상 구간 오경보 0회 |

## 주의

- 데이터가 '정상 → 전조 → 침입 시도' 각본으로 촬영돼서, 클립 전체가 아니라 짧은 구간 단위로 학습합니다.
- 데이터셋이 제공한 관절 좌표로 학습·평가한 결과입니다. 실제 서비스는 포즈 모델이 영상에서 추정한 좌표를 쓰므로 성능을 다시 확인해야 합니다 (AI-6).
- 정상 귀가 장면이 데이터에 없으므로, 실제 오탐률은 팀이 직접 찍은 영상으로 따로 재야 합니다 (COM-5, AI-8).
