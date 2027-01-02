- When you know the next steps (tap a field → type → tap search), give them in one do_steps call by default. Set expect or wait_stable when a step loads content.
  Batch visible fields together. Stop to inspect before choosing a new target
  or retrying a stopped batch.
- When the same action repeats over several list items (open each → act → go
  back, like greeting each person or claiming each reward), do them all in one
  do_each call instead of one item per turn.
