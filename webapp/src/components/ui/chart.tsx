interface ChartProps {
  data: { label: string; value: number }[];
  unit: string;
}

export function Chart({ data, unit }: ChartProps) {
  if (!data.length) return <p className="py-12 text-center text-sm text-muted-foreground">No data available.</p>

  const values = data.map(point => point.value)
  const max = Math.max(...values, 1)
  const min = Math.min(...values, 0)
  const points = data.map((point, index) => ({
    ...point,
    x: data.length === 1 ? 175 : 44 + (index / (data.length - 1)) * 254,
    y: 132 - ((point.value - min) / (max - min)) * 116,
  }))

  return (
    <div className="space-y-3">
      <svg aria-hidden="true" className="block w-full" viewBox="0 0 320 160">
        <g className="stroke-border" strokeWidth="1">
          {[16, 74, 132].map(y => <line key={y} x1={44} x2={298} y1={y} y2={y} />)}
        </g>
        <g className="fill-muted-foreground text-[10px]" textAnchor="end">
          <text x={38} y={20}>{max.toLocaleString(undefined, { notation: "compact" })}</text>
          <text x={38} y={136}>{min.toLocaleString(undefined, { notation: "compact" })}</text>
        </g>
        <polyline points={points.map(point => `${point.x},${point.y}`).join(" ")} fill="none" className="stroke-primary" strokeWidth="2" strokeLinejoin="round" />
        {points.map(point => (
          <g key={point.label}>
            <circle cx={point.x} cy={point.y} r="3" className="fill-primary" />
            <text x={point.x} y={151} className="fill-muted-foreground text-[10px]" textAnchor="middle">{point.label}</text>
          </g>
        ))}
      </svg>
      <details className="text-sm text-foreground">
        <summary className="w-fit cursor-pointer font-medium">View {unit.toLowerCase()} data</summary>
        <table className="mt-3 w-full text-left">
          <thead className="text-muted-foreground">
            <tr><th scope="col" className="pb-1 font-medium">Period</th><th scope="col" className="pb-1 text-right font-medium">{unit}</th></tr>
          </thead>
          <tbody>
            {data.map(point => (
              <tr key={point.label} className="border-t border-border">
                <th scope="row" className="py-1 font-normal">{point.label}</th>
                <td className="py-1 text-right tabular-nums">{point.value.toLocaleString()}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </details>
    </div>
  )
}
