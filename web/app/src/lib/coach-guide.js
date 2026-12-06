// @ts-check
export function bodyFacts(guide) {
  return [[guide?.weightKg, "体重", "kg"], [guide?.heightCm, "身高", "cm"], [guide?.fatPercent, "体脂率", "%"]]
    .filter(([n]) => typeof n === "number" && Number.isFinite(n)).map(([n, label, unit]) => label + " " + n + " " + unit).join(" · ");
}
