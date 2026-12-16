# Pong

A small single-player Pong for Prometeu, written in PBS. You are the mint paddle
on the left; the CPU is coral on the right. First to five points wins.

## Play through Studio

Open this project in Prometeu Studio, select your runtime installation and
press Play. The same match runs from a Shipper build in the headless runtime.

| Control | Action |
| --- | --- |
| Up / Down | Move your paddle; opposing directions cancel |
| A / Start | Start a match, skip the serve countdown or play again |
| Start / B during a rally | Pause |
| A / Start while paused | Resume the same rally |
| B while paused or after a match | Return to the main menu |

These are logical gamepad buttons; the desktop host supplies their keyboard or
controller bindings. Use the edge of your paddle to change the return angle.
The CPU moves more slowly and starts tracking when the ball enters its half.

## Compose the match

Open **Pong** in the Scenes tab. Under **Arena**, **Player paddle** and
**CPU paddle** are instances of the same **Paddle** prefab. Each inherits
`PaddleActor` and has its own controller. Select **Player paddle**, change
its Transform X from 42 to 64, apply and press Play. The paddle starts at its
new position and the ball bounces off its new edge. The ball also takes its
serve position from its own GameObject.

The **Match** object links both paddles and the ball. Its `MatchDirector`
handles the serve, rally, pause and first-to-five scoring. The ball tracks
position in quarter-pixel units and checks for collisions four times per tick.
The controller, ball and court behaviours are in [src/game](src/game).

Under **UI**, **Scoreboard** and **Match messages** each read a reference to
the director. Move **Match messages** to reposition the menu, countdown and
pause panel together. **Control hints** has its own transform at the bottom
of the screen. Their behaviours are in [hud.pbs](src/game/hud.pbs).

The Play composition selects the Pong scene. The **Arena** GameObject has an
`ArenaBackground` behaviour that draws the court and sets the background
color. Edit its red, green and blue fields in the Inspector to change that color.
The scene session starts and advances through the Studio-generated entry point.
