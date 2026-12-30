import React, { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ticks, type Plot } from './growth';
import styles from './growth-chart.scss';

const HEIGHT = 420;
const MARGIN = { top: 28, right: 56, bottom: 48, left: 56 };

interface GrowthPlotProps {
  plot: Plot;
  title: string;
  xLabel: string;
  yLabel: string;
  /** What a point says when it is pointed at or reached with the arrow keys. */
  describe: (index: number) => string[];
}

/** Signed, with a true minus sign: +2, 0, −3. */
export function signed(z: number, places = 0): string {
  const text = Math.abs(z).toFixed(places);
  return Number(text) === 0 ? text : `${z < 0 ? '−' : '+'}${text}`;
}

/**
 * The WHO lines and the child's points. The lines are grey and told apart by dash and by the label at
 * their end: a colour per line would read as a verdict on the child. Drawn as plain SVG because
 * @carbon/charts can neither label a line at its end nor give each line its own dash.
 */
const GrowthPlot: React.FC<GrowthPlotProps> = ({ plot, title, xLabel, yLabel, describe }) => {
  const { t } = useTranslation();
  const frame = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(800);
  const [active, setActive] = useState<number | null>(null);

  useEffect(() => {
    if (!frame.current) return undefined;
    const observer = new ResizeObserver(([entry]) => setWidth(Math.max(320, entry.contentRect.width)));
    observer.observe(frame.current);
    return () => observer.disconnect();
  }, []);
  useEffect(() => setActive(null), [plot]);

  const { xDomain, yDomain, lines, points } = plot;
  const x = (value: number) =>
    MARGIN.left + ((value - xDomain[0]) / (xDomain[1] - xDomain[0])) * (width - MARGIN.left - MARGIN.right);
  const y = (value: number) =>
    HEIGHT - MARGIN.bottom - ((value - yDomain[0]) / (yDomain[1] - yDomain[0])) * (HEIGHT - MARGIN.top - MARGIN.bottom);
  const path = (part: Array<[number, number]>) =>
    part.map(([px, py], index) => `${index ? 'L' : 'M'}${x(px).toFixed(1)},${y(py).toFixed(1)}`).join('');
  const right = width - MARGIN.right;
  const bottom = HEIGHT - MARGIN.bottom;

  // Whole months or centimetres. The steps for age all meet 12 months.
  const span = xDomain[1] - xDomain[0];
  const xStep = xDomain[0] === 0 ? (span <= 2 ? 0.5 : span <= 12 ? 1 : span <= 24 ? 2 : span <= 36 ? 3 : 6) : 5;
  const xTicks = Array.from({ length: Math.floor(span / xStep) + 1 }, (_, index) => xDomain[0] + index * xStep);
  const yTicks = ticks(yDomain, 8);

  const onPointerMove = (event: React.PointerEvent<SVGSVGElement>) => {
    const box = event.currentTarget.getBoundingClientRect();
    const distances = points.map((point) =>
      Math.hypot(x(point.x) - (event.clientX - box.left), y(point.y) - (event.clientY - box.top)));
    const nearest = distances.indexOf(Math.min(...distances));
    setActive(distances[nearest] <= 32 ? nearest : null);
  };
  const onKeyDown = (event: React.KeyboardEvent) => {
    const move = { ArrowRight: 1, ArrowLeft: -1 }[event.key];
    if (move) {
      event.preventDefault();
      setActive((current) => (current === null
        ? (move > 0 ? 0 : points.length - 1)
        : Math.min(points.length - 1, Math.max(0, current + move))));
    } else if (event.key === 'Escape') {
      setActive(null);
    }
  };

  const shown = active !== null && active < points.length ? points[active] : null;
  const tooltip = shown && active !== null ? describe(active) : [];
  const onLeft = shown ? x(shown.x) > width / 2 : false;

  return (
    <div className={styles.plot} ref={frame} style={{ height: HEIGHT }}>
      <svg
        viewBox={`0 0 ${width} ${HEIGHT}`}
        role="group"
        tabIndex={0}
        aria-label={t('growthPlotLabel', '{{title}}. {{count}} measurements plotted. Use the left and right arrow keys to read them, or the table view.', { title, count: points.length })}
        onPointerMove={onPointerMove}
        onPointerLeave={() => setActive(null)}
        onKeyDown={onKeyDown}
        onBlur={() => setActive(null)}
      >
        <g aria-hidden="true">
          {yTicks.map((tick) => (
            <g key={tick}>
              <line className={styles.grid} x1={MARGIN.left} x2={right} y1={y(tick)} y2={y(tick)} />
              <text className={styles.tick} x={MARGIN.left - 8} y={y(tick)} dy="0.32em" textAnchor="end">{tick}</text>
            </g>
          ))}
          {xTicks.map((tick) => (
            <text key={tick} className={styles.tick} x={x(tick)} y={bottom + 18} textAnchor="middle">{tick}</text>
          ))}
          <line className={styles.axis} x1={MARGIN.left} x2={right} y1={bottom} y2={bottom} />
          <text className={styles.axisLabel} x={(MARGIN.left + right) / 2} y={HEIGHT - 8} textAnchor="middle">{xLabel}</text>
          <text className={styles.axisLabel} transform={`translate(14 ${(MARGIN.top + bottom) / 2}) rotate(-90)`} textAnchor="middle">
            {yLabel}
          </text>
          {lines.map(({ z, parts }) => {
            const [endX, endY] = parts[parts.length - 1][parts[parts.length - 1].length - 1];
            const name = z === 0 ? 'median' : Math.abs(z) === 2 ? 'two' : 'three';
            return (
              <g key={z} data-z={z}>
                {parts.map((part, index) => <path key={index} className={styles[name]} d={path(part)} />)}
                <text className={styles.lineLabel} x={x(endX) + 8} y={y(endY)} dy="0.32em">{signed(z)}</text>
              </g>
            );
          })}
          <text className={styles.tick} x={width} y={12} textAnchor="end">{t('zScore', 'Z-score')}</text>
          <path className={styles.child} d={path(points.map((point) => [point.x, point.y]))} />
          {points.map((point, index) => (
            <circle
              key={point.row.id}
              className={index === active ? styles.pointActive : styles.point}
              cx={x(point.x)}
              cy={y(point.y)}
              r={(index === active ? 7 : 5) - (points.length > 25 ? 1.5 : 0)}
            />
          ))}
        </g>
      </svg>
      {shown ? (
        <div
          className={styles.tooltip}
          style={{
            top: Math.max(0, y(shown.y) - 40),
            ...(onLeft ? { right: width - x(shown.x) + 14 } : { left: x(shown.x) + 14 }),
          }}
        >
          {tooltip.map((line) => <div key={line}>{line}</div>)}
        </div>
      ) : null}
      <div className={styles.visuallyHidden} aria-live="polite">{tooltip.join(', ')}</div>
    </div>
  );
};

export default GrowthPlot;
