# 통합 4클래스 모델 입력·출력 규격 (AI-14 → AI-6)

`train_climb_final.py`가 만드는 `final_unified_seed0.pt`와, 임시로 쓰는 Fold 1 체크포인트(`best_seed0.pt`)의 사용 규격이에요.

## 1. 모델 불러오기

```python
import torch
from train_baseline import GRUClassifier, predict   # ai/baseline

ck = torch.load("final_unified_seed0.pt", map_location="cpu")
model = GRUClassifier(n_joints=16, n_ch=3, hidden=128, n_cls=4)
model.load_state_dict(ck["model"])        # 최종 모델: {"model": state_dict, "config": {...}}
# model.load_state_dict(torch.load("best_seed0.pt"))   # Fold 1 임시 모델: state_dict만 저장됨
model.eval()
prob = predict(model, X, device)           # X: (N, 48, 16, 3) float32 → (N, 4) softmax
```

## 2. 입력 X (구간 1개 = (48, 16, 3))

| 항목 | 규격 |
|---|---|
| 시간 | 15fps(30fps 영상은 2프레임마다 1장) × 48프레임 ≈ 3.2초 |
| 관절 16개 순서 | Nose, Neck, RShoulder, RElbow, RWrist, LShoulder, LElbow, LWrist, MidHip, RHip, RKnee, RAnkle, LHip, LKnee, LAnkle, **DoorLock** (`prepare_door_dataset.JOINTS`) |
| COCO17 → 15점 | `extract_pose.coco_to_15` 그대로. Neck·MidHip은 양쪽 어깨·골반이 모두 보일 때만 평균, 신뢰도 < 0.3 관절은 결측 |
| 채널 3개 | (x, y, 신뢰도). 신뢰도 1 = 관측, 0.5 = 보간, 0 = 결측 |
| 보간 | `prepare_door_dataset.interpolate(kp, max_gap=8)` 그대로 (8프레임 이하의 중간 결측만 선형 보간) |
| 정규화 | `prepare_door_dataset.make_windows`와 같은 방식: 구간 안 MidHip 평균을 원점, Neck–MidHip 거리의 구간 중앙값을 1로. 그 뒤 NaN → 0, **신뢰도 0인 관절은 x·y도 0** |
| 정규화 불가 | 구간 내 MidHip이나 Neck이 전부 결측이거나 몸통 길이 중앙값 < 1e-3이면 그 구간은 판정하지 않음 (학습 데이터에서도 빠짐) |
| 도어락(16번째 점) | 카메라 설정에 도어락 위치가 있으면 매 프레임 그 픽셀 좌표를 넣고 다른 관절과 **같은 원점·배율로 정규화**, 신뢰도 1. 없으면 (0, 0, 0). 학습 때 문 앞 구간 50%에서 도어락을 지웠고, 도어락을 전부 지워도 침입 시도 F1은 0.016만 떨어짐 |

구현은 `make_windows(kp_interp, conf, coarse, fine, 48, stride, purity=0.0)`에 coarse를 모두 0으로 넣어 호출하면 같은 정규화 결과를 얻을 수 있어요 (라벨 판정 없이 정규화만 쓰는 방법).

## 3. 출력

| 인덱스 | 클래스 | 파이프라인 값 |
|---|---|---|
| 0 | 정상 | – |
| 1 | 전조 (문 앞 서성거림 등) | 참고 |
| 2 | 침입 시도 | `p_intrusion = prob[:, 2]` |
| 3 | 월담 | `p_climb = prob[:, 3]` |

| 판정 | 현재 기준 | 근거 |
|---|---|---|
| 침입 시도 | `p_intrusion ≥ 0.7`이 5구간 연속이면 경보 (문 앞 베이스라인 규칙) | AI-2 경보 시뮬레이션. AI-5에서 재조정 |
| 월담 | `p_climb ≥ 0.5` (AI-14 평가 기준, 구간 단위) | AI-14 결과는 연속 조건 없이 잰 값. 경보 규칙(연속 구간 수)은 AI-5에서 정함 |

- 4클래스 softmax라 `p_intrusion`과 `p_climb`은 서로 경쟁해요. 월담 장면이 '침입 시도'로 나와도 서비스 알림은 나가므로, 알림 기준 탐지율은 AI-8에서 `max(p_intrusion, p_climb)` 같은 합친 기준으로도 볼게요.
- AI-14 테스트(필터 없는 테스트, 장소 2-fold 합침): 월담 F1 0.730 (95% CI 0.562~0.826), 월담 클립 탐지율 0.806. 문 앞 침입 시도 F1 0.908~0.910.

## 4. 최종 모델 학습 설정

- 데이터: 월담 네 장소(PLACE01·02·03·08) 전체 + 문 앞 train/val/test 전체, 추적 오류 2클립 제외 (`ai/labeling/exclude_clips.csv`)
- 필터: 빈 프레임 > 20%, 골반 점프 > 3, 좌표 크기 > 10 구간 제외 (모든 클래스 동일)
- 증강: 기본(좌우 반전·크기·잡음·관절 10% 누락) + 무릎·발목 제거(50%) + 문 앞 도어락 결측(50%)
- 가중치: 세부 클래스 기준 (문 앞 3클래스 + step_over·climb_wall·pulling·walking)
- 에폭: val이 없으므로 통합 모델 Fold 1·2의 seed별 best_epoch 중앙값으로 고정, seed 0
- 한계: 이진 vs 통합, 필터 20% vs 50%는 테스트 장소 결과로 골랐음. 12월 개선 때는 val로 정하고 테스트는 마지막에 한 번만 봄
