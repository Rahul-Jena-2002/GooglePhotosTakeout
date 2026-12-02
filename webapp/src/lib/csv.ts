export function serializeCsv(rows: readonly (readonly string[])[]) {
  return rows.map(row => row.map(cell => {
    const text = /^[\s\uFEFF]*[=+\-@＝＋－＠]|^[\t\r\n]/u.test(cell) ? "'" + cell : cell
    return '"' + text.replace(/"/g, '""') + '"'
  }).join(",")).join("\r\n")
}

export function downloadCsv(filename: string, rows: readonly (readonly string[])[]) {
  const url = URL.createObjectURL(new Blob([serializeCsv(rows)], { type: "text/csv;charset=utf-8" }))
  const link = document.createElement("a")
  link.href = url
  link.download = filename
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 0)
}
