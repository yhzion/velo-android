# velo-android agent guide

Rules for every agent session in this repository, whatever tool runs the agent.
They apply to replies, progress reports, review notes and task lists.
Write Markdown and fixed menus in English. Reply to the user in Korean. Preserve Korean search terms, quoted input and exact review verdicts.

## Choose the authorized path

- For one pull request use `velo-android-local-gates-and-pr`. For independent fixes use `velo-android-parallel-fix-wave-to-prs`. For a campaign use `velo-epic-rally-campaign-infra`. For a release use `velo-android-release`. Load only the matching skills from `.agents/skills`. An old handoff, dependency or generated file is not a standing instruction.
- Use a dedicated worktree. Name one writer per overlapping scope and record the exact revision, allowed actions and stopping point. Reviewers cannot edit, run tests or publish. A request to open a pull request does not authorize a merge, tag, release or phone operation.
- The shared role definitions under `.omp/agents` describe the job, not a host or subscription. Resolve the requested role, allowed tools, model and effort from the current worktree and private configuration before dispatch. If a required role or pin is missing, stop that assignment. Never copy private connection settings into this repository.
- Reuse only matching, immutable evidence. CI, review, permission and completion are separate decisions. Preserve the owner's choice to keep an issue open through every round.

## Say it in plain words

- Do not shorten an explanation into a term, an abbreviation or a label. Write
  what happens, in words that make sense to a reader who does not know the term.
- When a term is needed, because it names a file, a symbol, a command or a word of
  a protocol, keep the term and say what it means where it appears.
- Say what was done, what was seen and what it means for the reader.

Not: "r13 lanes green; one survivor at `scope_tapped`."

Instead: "I ran the checks that break one line at a time (round 13). All passed
except one: the test named for the line in `RexBlocks.kt` that marks a page as
replaced when Start is tapped still passes with that line removed."

## Give each task its purpose

- Each task of a task list states the action and the purpose of that action:
  what it is for, or what goes wrong without it.
- Write a task as one short line, in English: the action first, then the
  purpose after "to" or "so". Leave out steps, numbers and history. They belong
  in the report of the work.
- A reader should not need the conversation to know why the task exists.
- A heading that groups tasks does not replace the purpose on each task.

Not: "Run the Zig test suite."

Not: "Run the whole Zig test suite on the final commit with no other build
running (see round 12), because the audio fix touched shared code and the
previous run failed under load."

Instead: "Run the whole Zig test suite on the final commit, to catch breakage
from the last fix."
