import { useId } from "react"

type RatingFieldProps = {
  label: string
  rating: number
  onChange: (rating: number) => void
}

export function RatingField({ label, rating, onChange }: RatingFieldProps) {
  const name = useId()

  return (
    <fieldset className="min-w-0">
      <legend className="mb-2 text-sm font-medium">{label}</legend>
      <div className="flex flex-wrap gap-2">
        {[1, 2, 3, 4, 5].map((score) => (
          <label key={score} className="cursor-pointer">
            <input
              className="peer sr-only"
              type="radio"
              name={name}
              value={score}
              checked={rating === score}
              onChange={() => onChange(score)}
              required
            />
            <span className="grid size-11 place-items-center rounded-md border border-zinc-300 text-sm font-semibold peer-checked:border-foreground peer-checked:bg-foreground peer-checked:text-background peer-focus-visible:outline peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ring dark:border-zinc-700 dark:peer-checked:border-foreground">
              {score}<span className="sr-only"> out of 5</span>
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  )
}
