import { useEffect, useRef, useState } from "react";
import { api, listAll } from "../api/client";
import {
  errorMessage,
  label,
  rectFromPoints,
  unitNames,
  validateZone,
} from "../utils";
import { CommandSelect } from "./ui/CommandSelect";
import { EditorActions } from "./EditorActions";

const emptyForm = (cameraId = "") => ({
  editing: false,
  zone_id: "",
  camera_id: cameraId,
  name: "",
  type: "PRIVATE",
  rect: null,
  door_lock_point: null,
  unit_ids: [],
});
const fromZone = (zone) => ({
  ...zone,
  editing: true,
  unit_ids: zone.units.map((u) => u.unit_id),
});
const rounded = (n) => Math.round(n * 10000) / 10000;

export default function Zones() {
  const [cameras, setCameras] = useState([]);
  const [units, setUnits] = useState([]);
  const [cameraId, setCameraId] = useState("");
  const [zones, setZones] = useState([]);
  const [form, setForm] = useState(emptyForm());
  const [tool, setTool] = useState("rect");
  const [image, setImage] = useState(null);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [revision, setRevision] = useState(0);
  const start = useRef(null);
  const frame = useRef(null);
  const imageRequest = useRef(0);
  const feedbackTimer = useRef(null);
  const camera = cameras.find((c) => c.camera_id === cameraId);
  useEffect(() => {
    const controller = new AbortController();
    Promise.all([
      listAll("cameras", {}, controller.signal),
      listAll("units", {}, controller.signal),
    ])
      .then(([c, u]) => {
        setCameras(c);
        setUnits(u);
        if (c.length) {
          setCameraId(c[0].camera_id);
          setForm(emptyForm(c[0].camera_id));
        }
      })
      .catch((e) => {
        if (e.name !== "AbortError") setError(errorMessage(e));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, []);
  useEffect(() => {
    if (!cameraId) return;
    const controller = new AbortController();
    listAll("zones", { camera_id: cameraId }, controller.signal)
      .then(setZones)
      .catch((e) => {
        if (e.name !== "AbortError") setError(errorMessage(e));
      });
    return () => controller.abort();
  }, [cameraId, revision]);
  useEffect(
    () => () => {
      if (image) URL.revokeObjectURL(image);
    },
    [image],
  );
  useEffect(() => () => clearTimeout(feedbackTimer.current), []);
  function selectCamera(id) {
    imageRequest.current += 1;
    setCameraId(id);
    setZones([]);
    setForm(emptyForm(id));
    setImage(null);
    setError("");
    setMessage("");
  }
  function selectZone(id) {
    const zone = zones.find((item) => item.zone_id === id);
    setForm(zone ? fromZone(zone) : emptyForm(cameraId));
    setError("");
    setMessage("");
  }
  function point(e) {
    const r = frame.current.getBoundingClientRect();
    return {
      x: rounded(Math.max(0, Math.min(1, (e.clientX - r.left) / r.width))),
      y: rounded(Math.max(0, Math.min(1, (e.clientY - r.top) / r.height))),
    };
  }
  function pointerDown(e) {
    if (e.button !== 0) return;
    setMessage("");
    e.currentTarget.setPointerCapture(e.pointerId);
    const p = point(e);
    if (tool === "point") {
      setForm((f) => ({ ...f, door_lock_point: p }));
      return;
    }
    start.current = p;
    setForm((f) => ({ ...f, rect: { ...p, width: 0, height: 0 } }));
  }
  function pointerMove(e) {
    if (start.current) {
      const rect = rectFromPoints(start.current, point(e));
      setForm((f) => ({ ...f, rect }));
    }
  }
  function pointerUp(e) {
    if (start.current) {
      const rect = rectFromPoints(start.current, point(e));
      setForm((f) => ({ ...f, rect }));
      start.current = null;
    }
  }
  function loadImage(e) {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    const requestId = ++imageRequest.current;
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      if (requestId !== imageRequest.current) {
        URL.revokeObjectURL(url);
        return;
      }
      if (
        !camera ||
        Math.abs(img.width / img.height - camera.width / camera.height) > 0.01
      ) {
        URL.revokeObjectURL(url);
        setError(
          "이미지 비율이 선택한 카메라의 원본 프레임 비율과 다릅니다. 원본 전체 화면 이미지를 선택해 주세요.",
        );
        return;
      }
      setError("");
      setImage(url);
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      if (requestId === imageRequest.current)
        setError("이미지를 읽을 수 없습니다.");
    };
    img.src = url;
  }
  async function save(e) {
    e.preventDefault();
    setMessage("");
    const invalid = validateZone(form);
    if (invalid) {
      setError(invalid);
      return;
    }
    const body = {
      name: form.name.trim(),
      type: form.type,
      rect: Object.fromEntries(
        Object.entries(form.rect).map(([k, v]) => [k, rounded(v)]),
      ),
      door_lock_point: form.door_lock_point,
      unit_ids: form.type === "PRIVATE" ? form.unit_ids : [],
    };
    if (!form.editing) {
      body.zone_id = form.zone_id;
      body.camera_id = form.camera_id;
    }
    setBusy(true);
    setError("");
    try {
      const result = await api.saveZone(
        form.editing ? form.zone_id : null,
        body,
      );
      setForm(fromZone(result));
      setRevision((n) => n + 1);
      clearTimeout(feedbackTimer.current);
      setMessage("저장되었습니다");
      feedbackTimer.current = setTimeout(() => setMessage(""), 1000);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  const r = form.rect;
  return (
    <>
      <div className="page-heading">
        <div>
          <p className="eyebrow">ZONE CONFIGURATION</p>
          <h1>감시영역 설정</h1>
          <p>카메라별 영역과 대상 세대를 설정합니다.</p>
        </div>
      </div>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {loading ? (
        <div className="panel empty">카메라 정보를 불러오는 중…</div>
      ) : !cameras.length ? (
        <div className="panel empty">등록된 카메라가 없습니다.</div>
      ) : (
        <>
          <div className="zone-selectors">
            <CommandSelect
              label="카메라"
              description={
                camera
                  ? `원본 ${camera.width} × ${camera.height}`
                  : "카메라를 선택해 주세요."
              }
              placeholder="카메라 선택"
              value={cameraId}
              onChange={(id) => {
                if (id !== cameraId) selectCamera(id);
              }}
              options={cameras.map((c) => ({
                value: c.camera_id,
                label: c.name,
                description: `${c.camera_id} · 건물 ${c.building_id}`,
              }))}
            />
            <CommandSelect
              label="감시영역"
              description="카메라별 감시영역"
              placeholder="감시영역 선택"
              value={form.editing ? form.zone_id : ""}
              onChange={selectZone}
              options={[
                {
                  value: "",
                  label: "+ 새 영역 추가",
                  description: "영역을 새로 만듭니다.",
                },
                ...zones.map((z) => ({
                  value: z.zone_id,
                  label: z.name,
                  description: `${label(z.type)} · ${unitNames(z.units)} · ${z.zone_id}`,
                })),
              ]}
            />
          </div>
          <section className="panel zone-editor">
            <div className="panel-heading">
              <div>
                <h2>영역 지정</h2>
                <p>원본 프레임 기준</p>
              </div>
            </div>
            <div className="image-help">
              서버 스냅샷 미지원 · 원본 전체 화면 이미지를 선택하세요. 이미지는
              서버에 저장되지 않습니다.
            </div>
            <EditorActions
              tool={tool}
              onToolChange={setTool}
              onImageChange={loadImage}
              onResetPoint={() => {
                setMessage("");
                setForm((f) => ({ ...f, door_lock_point: null }));
              }}
            />
            <div
              ref={frame}
              className={`frame ${tool}`}
              style={{
                aspectRatio: `${camera?.width || 16} / ${camera?.height || 9}`,
              }}
              onPointerDown={pointerDown}
              onPointerMove={pointerMove}
              onPointerUp={pointerUp}
              onPointerCancel={() => {
                start.current = null;
              }}
              role="img"
              aria-label="감시영역 좌표 지정 화면. 아래 좌표 입력란으로도 설정할 수 있습니다."
            >
              {image ? (
                <img src={image} alt="" draggable="false" />
              ) : (
                <div className="frame-placeholder">
                  원본 이미지 선택
                  <br />
                  <small>이미지 없이도 좌표를 지정할 수 있습니다.</small>
                </div>
              )}
              {r && Object.values(r).every(Number.isFinite) && (
                <div
                  className="rect-overlay"
                  style={{
                    left: `${r.x * 100}%`,
                    top: `${r.y * 100}%`,
                    width: `${r.width * 100}%`,
                    height: `${r.height * 100}%`,
                  }}
                />
              )}
              {form.door_lock_point &&
                Object.values(form.door_lock_point).every(Number.isFinite) && (
                  <div
                    className="point-overlay"
                    style={{
                      left: `${form.door_lock_point.x * 100}%`,
                      top: `${form.door_lock_point.y * 100}%`,
                    }}
                  />
                )}
            </div>
            <p className="hint">
              {tool === "rect"
                ? "드래그하여 영역을 지정하세요."
                : "클릭하여 도어락을 지정하세요."}{" "}
              좌표 범위: 0~1
            </p>
            <form
              onSubmit={save}
              onChange={() => setMessage("")}
              className="zone-form"
            >
              <section
                className="zone-form-section"
                aria-labelledby="zone-info-heading"
              >
                <div className="zone-section-heading">
                  <div>
                    <h3 id="zone-info-heading">기본 정보</h3>
                    <p>영역의 이름과 유형을 설정합니다.</p>
                  </div>
                  {form.editing && (
                    <span className="zone-form-badge">수정 중</span>
                  )}
                </div>
                <div className="form-grid">
                  <label>
                    영역 ID
                    <input
                      value={form.zone_id}
                      disabled={form.editing}
                      maxLength={64}
                      onChange={(e) =>
                        setForm({ ...form, zone_id: e.target.value })
                      }
                      placeholder="zone-201-door"
                      required
                    />
                  </label>
                  <label>
                    위치 이름
                    <input
                      value={form.name}
                      maxLength={100}
                      onChange={(e) =>
                        setForm({ ...form, name: e.target.value })
                      }
                      placeholder="예: 201호 현관"
                      required
                    />
                  </label>
                  <label>
                    영역 유형
                    <select
                      value={form.type}
                      onChange={(e) =>
                        setForm({
                          ...form,
                          type: e.target.value,
                          unit_ids:
                            e.target.value === "COMMON" ? [] : form.unit_ids,
                        })
                      }
                    >
                      <option value="PRIVATE">세대 전용</option>
                      <option value="COMMON">공용</option>
                    </select>
                  </label>
                </div>
              </section>
              <section
                className="zone-form-section"
                aria-labelledby="zone-coordinates-heading"
              >
                <div className="zone-section-heading">
                  <div>
                    <h3 id="zone-coordinates-heading">좌표 설정</h3>
                    <p>화면에서 지정하거나 직접 입력할 수 있습니다.</p>
                  </div>
                </div>
                <div className="zone-coordinates">
                  <fieldset>
                    <legend>영역 좌표</legend>
                    <div className="coordinate-grid">
                      {[
                        ["x", "X"],
                        ["y", "Y"],
                        ["width", "너비"],
                        ["height", "높이"],
                      ].map(([key, name]) => (
                        <label key={key}>
                          {name}
                          <input
                            type="number"
                            min="0"
                            max="1"
                            step="0.0001"
                            value={Number.isFinite(r?.[key]) ? r[key] : ""}
                            onChange={(e) =>
                              setForm((f) => ({
                                ...f,
                                rect: {
                                  x: 0,
                                  y: 0,
                                  width: 0,
                                  height: 0,
                                  ...f.rect,
                                  [key]:
                                    e.target.value === ""
                                      ? NaN
                                      : Number(e.target.value),
                                },
                              }))
                            }
                          />
                        </label>
                      ))}
                    </div>
                  </fieldset>
                  <fieldset>
                    <legend>
                      도어락 좌표{" "}
                      <span className="zone-field-note">
                        {form.type === "PRIVATE" ? (
                          <>
                            <svg
                              viewBox="0 0 16 16"
                              width="14"
                              height="14"
                              fill="none"
                              stroke="currentColor"
                              strokeWidth="1.5"
                              strokeLinecap="round"
                              aria-hidden="true"
                            >
                              <circle cx="8" cy="8" r="6.25" />
                              <path d="M8 4.5v4M8 11.3h.01" />
                            </svg>
                            필수
                          </>
                        ) : (
                          "선택"
                        )}
                      </span>
                    </legend>
                    <div className="coordinate-grid point-coordinates">
                      {["x", "y"].map((key) => (
                        <label key={key}>
                          {key.toUpperCase()}
                          <input
                            type="number"
                            min="0"
                            max="1"
                            step="0.0001"
                            value={
                              Number.isFinite(form.door_lock_point?.[key])
                                ? form.door_lock_point[key]
                                : ""
                            }
                            onChange={(e) =>
                              setForm((f) => ({
                                ...f,
                                door_lock_point: {
                                  x: NaN,
                                  y: NaN,
                                  ...f.door_lock_point,
                                  [key]:
                                    e.target.value === ""
                                      ? NaN
                                      : Number(e.target.value),
                                },
                              }))
                            }
                          />
                        </label>
                      ))}
                    </div>
                  </fieldset>
                </div>
              </section>
              <section
                className="zone-form-section"
                aria-labelledby="zone-units-heading"
              >
                <div className="zone-section-heading">
                  <div>
                    <h3 id="zone-units-heading">대상 세대</h3>
                    <p>
                      {form.type === "PRIVATE"
                        ? "알림을 받을 세대를 선택하세요."
                        : "공용 영역은 주민에게 표시하거나 알리지 않습니다."}
                    </p>
                  </div>
                  {form.type === "PRIVATE" && (
                    <span className="zone-form-badge">
                      {form.unit_ids.length}개 선택
                    </span>
                  )}
                </div>
                <fieldset>
                  <legend className="sr-only">
                    대상 세대{" "}
                    {form.type === "PRIVATE"
                      ? "(1개 이상 선택)"
                      : "(공용 영역은 선택 불가)"}
                  </legend>
                  <div className="unit-options">
                    {units
                      .filter((u) => u.building_id === camera?.building_id)
                      .map((u) => (
                        <label key={u.unit_id}>
                          <input
                            type="checkbox"
                            disabled={form.type === "COMMON"}
                            checked={form.unit_ids.includes(u.unit_id)}
                            onChange={(e) =>
                              setForm((f) => ({
                                ...f,
                                unit_ids: e.target.checked
                                  ? [...f.unit_ids, u.unit_id]
                                  : f.unit_ids.filter((id) => id !== u.unit_id),
                              }))
                            }
                          />{" "}
                          <span>{u.name}</span>
                        </label>
                      ))}
                    {!units.some(
                      (u) => u.building_id === camera?.building_id,
                    ) && <span className="muted">등록된 세대가 없습니다.</span>}
                  </div>
                </fieldset>
              </section>
              <div className="zone-form-actions">
                {!form.editing && (
                  <p>영역 ID와 카메라는 저장 후 변경할 수 없습니다.</p>
                )}
                <button className="primary zone-save-button" disabled={busy}>
                  {busy ? "저장 중…" : "영역 변경 저장"}
                </button>
              </div>
              <div
                className="zone-save-feedback"
                role="status"
                aria-live="polite"
              >
                {message}
              </div>
            </form>
          </section>
        </>
      )}
    </>
  );
}
