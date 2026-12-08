# First-release rules contract / 首版规则约定

## Table

- Standard 52-card No-Limit Texas Hold’em, 2–9 seated players, no jokers and no rake.
- Each player receives two private cards; the board is flop (3), turn (1), river (1).
- The best five-card combination from seven available cards wins. Suits have no rank.
- Aces are high except in A-2-3-4-5 straights; straights never wrap.

## Button, blinds and action

- With 3+ players, the button moves clockwise to the next active seat; small blind is left of the button and big blind is next.
- Preflop action begins left of the big blind; postflop action begins with the first active seat left of the button.
- Heads-up: the button posts the small blind and acts first preflop; the big blind acts first postflop.
- A short blind is all-in and does not reduce the table’s normal call or minimum-raise baseline.

## Betting

- Commands use `amountTo`: the player’s total contribution on the current street after the action.
- When unopened, the minimum bet is one big blind unless the player can only make a shorter all-in.
- The minimum raise increment is the previous full bet or full raise increment.
- A short all-in is legal. It does not by itself reopen raising for a player who already acted; cumulative increases reaching a full raise do reopen it.
- A round ends only after every non-folded, non-all-in player has acted and matched the current wager.
- If all remaining players are all-in, the host deals the remaining board automatically.

## Pots and showdown

- Main and side pots are built from ascending all-in contribution levels.
- Folded contributions remain in pots, but folded players cannot win.
- Each pot is awarded independently. Exact ties split that pot.
- Odd chips are awarded clockwise starting left of the button among that pot’s winners.
- If only one player remains after folds, that player wins without revealing cards.

## Chip modes

- **Casual refill:** players may refill to the configured buy-in only between hands. Zero chips means waiting to refill, not elimination.
- **Fixed-stack knockout:** no refills. A player at zero after settlement is eliminated; the last remaining player wins. Blind changes apply only between hands.

## Connection behavior

- The host phone is authoritative. Clients submit intents and never calculate authoritative outcomes.
- A disconnected acting player checks when legal, otherwise folds at timeout.
- A disconnected player sits out after the current hand.
- The host may recover locally from its last committed snapshot. The first release does not migrate hosting to another phone.
