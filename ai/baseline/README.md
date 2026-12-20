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

## 최종 모델까지

서비스에 쓰는 모델은 이 베이스라인에서 두 번 바뀌었습니다. 수치와 판단 근거는 최종 보고서 4장과 부록 B, 결정 문서 D-03·D-17에 있습니다.

| 단계 | 모델 (`model_version`) | 학습 데이터 | 스크립트 |
|---|---|---|---|
| AI-1·AI-2 베이스라인 | 문 앞 3클래스 GRU | AIHub 문 앞 침입 (건물 단위 분할) | `prepare_door_dataset.py` → `train_baseline.py` → `eval_alarm.py` |
| AI-14 통합 모델 (11/4) | `unified-gru-0.1` (정상·전조·침입 시도·월담 4클래스) | AIHub 문 앞 + 월담 4장소 | `train_climb.py`(장소 교차 평가) → `train_climb_final.py`(전체 학습) |
| AI-17 재학습 (12/1, **최종**) | `unified-gru-com8-1201` | 위 데이터 + COM-8(팀이 찍은 문 앞 정상·침입 연기) | `ai/labeling/merge_judgments.py` → `ai/tools/build_com8.py --merge-door` → `train_climb_final.py --door <합친 폴더>` |

- 구조는 세 단계 모두 같습니다: 3.2초 구간(48프레임) × 관절 15개 + 도어락 위치, 2층 양방향 GRU (hidden 128).
- 월담 클래스는 통합 모델에 남아 있지만 서비스에서는 쓰지 않습니다(D-03, 12/12 제외).
- 위 '결과' 표의 F1 0.930은 AI-1 베이스라인을 AIHub 테스트 건물에서 잰 값입니다. 통합 모델과 최종 모델은 AIHub 테스트 건물까지 학습에 써서 같은 조건의 값이 없습니다.

### 왜 재학습했나 (D-17)

AIHub에는 도어락을 정상적으로 쓰는 CCTV 시점 장면이 없어서, 팀이 찍은 평가 영상(COM-5)에서 정상 귀가에 경보가 많이 났습니다. 그래서 문 앞 정상 장면 중심으로 학습 영상을 따로 찍고(COM-8), 두 판정이 같고 장면 ID와도 맞는 클립의 A 구간만 학습에 썼습니다(`ai/labeling/README.md`의 'COM-8 두 명 판정 합치기', D-17).

### 학습 순서 (레포 루트, 경로는 각자 환경)

```powershell
# 1) COM-8 영상에서 관절 추출 (분류 없이 포즈까지만) → <출력>/poses/<영상>.npz
#    도어락 위치(16번째 점)는 클립마다 채운 뒤 다음 단계에 넣습니다
python inference/pipeline.py --videos <COM-8 영상 폴더> --out runs/com8_pose --no-model

# 2) 두 명 판정 합치기 → labels_train.csv (A 구간 + B 판정)
python ai/labeling/merge_judgments.py merge --segments <A 라벨 CSV> --judgments <B 판정표 CSV> --out com8_merged

# 3) COM-8 구간을 문 앞 데이터와 같은 형식으로 만들고 AIHub 문 앞 데이터와 합치기
python ai/tools/build_com8.py --poses <poses 폴더> --labels com8_merged/labels_train.csv --exclude com8_exclude.csv `
    --out runs/com8data --merge-door <문 앞 npz 폴더>

# 4) 통합 모델 전체 학습 (ai/baseline에서)
cd ai/baseline
python train_climb_final.py --climb <월담 npz 폴더> --door <3의 합친 폴더> --exclude-clips exclude_clips.csv `
    --epochs-from <장소 교차 평가 실행 폴더들> --seed 0
```

결과는 `runs_climb/<시각>_final_unified/final_unified_seed0.pt`입니다. 최종 모델은 `20261201_132045_final_unified` 실행이고, 재학습 전 모델과 파일 이름이 같아서 `models/unified_com8_1201.pt`로 복사해 씁니다(`inference/settings.yaml`). 각 스크립트의 정확한 옵션은 파일 맨 위 설명에 있습니다. Windows에서는 폴더 이름을 `com8`로 만들 수 없습니다(장치 예약어).

### 평가와 경보 규칙

- COM-5 평가(재학습에 쓰지 않음): `inference/pipeline.py`로 `events.csv`·`windows.csv`를 만든 뒤 `ai/tools/eval_ai8.py`로 오경보·탐지·지연·구간 AUC를 계산합니다. `ai/tools/sim_alarm.py`는 기존 k구간 연속 규칙(th·k) 비교용이라 체류 규칙 수치는 재현하지 않습니다.
- 주의 단계: `inference/rescore_poses.py`로 `features_frames.csv`(문 앞 여부)를 만든 뒤 같은 실행의 `windows.csv`와 함께 `ai/tools/eval_caution.py`에 넣습니다.
- 최종 경보 규칙(확률 0.5, 14초 중 40%, 주의 10초)은 COM-5 P1·P3에서 고르고 P2·P4·P5에서 평가했습니다. 값과 결과는 [inference/README.md](../../inference/README.md#최종-설정-settingsyaml-1220-기준)에 있습니다.

### 한계

- COM-8 촬영 장소가 COM-5 평가 장소와 겹칩니다(겹치지 않는 장소는 P1뿐). 그래서 재학습 전후 구간 AUC(0.686 → 0.723)에는 장소를 본 효과가 섞여 있고, 새 장소로의 일반화는 검증하지 못했습니다. P1만 보면 0.735 → 0.696입니다.
- 문을 하나씩 빼고 학습하면 성능이 크게 떨어집니다. 문 5곳 규모 데이터의 한계입니다.
- 평가 영상은 팀원이 연기한 장면이라 실제 침입과 다를 수 있습니다.

### 데이터와 모델 파일

AIHub 원본·전처리 결과(`data_door/`, `*.npz`), COM-5·COM-8 영상, 모델 가중치(`*.pt`)는 레포에 올리지 않습니다(`.gitignore`). AIHub 데이터는 재배포할 수 없으며 프로젝트가 끝나면 지웁니다.
