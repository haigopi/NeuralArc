package com.neuralarc.ui;

import com.neuralarc.util.FontLoader;
import com.neuralarc.util.ThemeColors;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;

public class HelpDialog extends JDialog {
    private static final Color CONTENT_BG = UIManager.getColor("Panel.background") != null
            ? UIManager.getColor("Panel.background")
            : Color.WHITE;
    private static final Color BODY_FG = ThemeColors.color("NeuralArc.Detail.foreground",
            UIManager.getColor("Label.foreground") != null ? UIManager.getColor("Label.foreground") : new Color(45, 45, 50));
    private static final Color SECTION_TITLE_FG = ThemeColors.color("NeuralArc.Section.titleForeground",
            UIManager.getColor("Label.foreground") != null ? UIManager.getColor("Label.foreground") : new Color(40, 40, 120));


    private static final Font HEADING_FONT = FontLoader.ui(Font.BOLD, 12f);
    private static final Font BODY_FONT    = FontLoader.ui(Font.PLAIN, 13);

    private static final String[][] CUSTOMER_FAQS = {
        {
            "Strategies - What can NeuralArc do for me?",
            "NeuralArc helps you turn a stock idea into a repeatable plan.\n\n" +
            "- You define the entry price, quantity, sell target, stop loss, and optional staged buy levels.\n" +
            "- The app monitors those rules locally and shows the current state in the strategy grid.\n" +
            "- You can start in simulation mode, review behavior, then promote a strategy to live only when you are ready.\n\n" +
            "The app is a decision-support and execution utility. It does not guarantee profit and it does not remove trading risk."
        },
        {
            "Strategies - What is Auto Analyze?",
            "Auto Analyze gives short-term, high-risk short-term, and long-term recommendations using recent market data.\n\n" +
            "- Today's Snapshot shows the latest available price, open, high, low, and close context.\n" +
            "- Short-Term Recommendation focuses on recent two-week behavior, expected dips, trend, volume, risk/reward, and confidence.\n" +
            "- High Risk Short-Term Recommendation uses only the latest two weeks for faster buy and sell levels with more aggressive risk assumptions.\n" +
            "- Long-Term Recommendation uses broader ranges, moving averages, ATR, market mode, and behavior-adjusted entry pricing.\n\n" +
            "You can apply a recommendation to the Current Strategy tab, review every value, and then choose whether to save."
        },
        {
            "Strategies - What are Loss Buy Levels?",
            "Loss Buy Levels are optional staged entries below your base buy price.\n\n" +
            "- Enable them when you want the strategy to add more shares at lower prices.\n" +
            "- Disable them when you want only the initial buy and no average-down behavior.\n" +
            "- The strategy will not trigger those rules when the feature is disabled.\n\n" +
            "Use these levels carefully because they can increase total exposure."
        },
        {
            "Funds & Buys - What happens when a buy needs more money than the account has?",
            "NeuralArc checks the account's buying power before it places an entry (base buy) or a Loss Buy Level. Buying power already excludes cash held by your other working buy orders, so it is the figure Alpaca itself judges a new buy against.\n\n" +
            "- If the account cannot pay for the buy, it is not sent. The strategy stays active; it does not fail, and a position you already hold keeps its stop loss and exits.\n" +
            "- The buy does not exist yet, so every poll asks again. The moment buying power covers it, for example because another position sold, the order is placed.\n" +
            "- If Alpaca still refuses a buy for insufficient buying power (for instance because the balance could not be read), the strategy stays as it was and the same buy is tried again after about a minute instead of failing.\n" +
            "- The Status column says \"Waiting for funds\" for an entry that has not been placed yet, or adds \"| Buy waiting for funds\" to a position you already hold, whose exits are still being watched. It disappears as soon as the buy is placed.\n" +
            "- Each wait is written to the Rules Triggered timeline once, as \"Waiting for funds\", with what the buy needs and what the account has.\n" +
            "- Manual buys are different: they answer straight away with Alpaca's own message.\n" +
            "- Paper and Live are separate accounts, each checked against its own buying power."
        },
        {
            "Funds & Buys - When is Buy Limit 2 placed?",
            "Only after Buy Limit 1 has filled completely, at the price and quantity currently set on the strategy.\n\n" +
            "- While Buy Limit 1 is still working, partly filled, cancelled or waiting for funds, Buy Limit 2 is not placed, so no cash is held for it.\n" +
            "- This holds on every path: the normal poll, recreating a missing order, and re-placing a level after you edit it.\n" +
            "- If you edit Buy Limit 1 after it filled so that it no longer matches what filled, it counts as not filled again and Buy Limit 2 waits for it."
        },
        {
            "Funds & Buys - Why was my Buy Limit 1 cancelled while the stock was rising?",
            "A resting Buy Limit 1 sits below your cost and can only fill if the stock falls. While the stock climbs well above your cost it holds cash it cannot use. NeuralArc cancels it, called standing it down, when both of these are true:\n\n" +
            "- The price has risen clearly: to the higher of 8% over the level and 2% over your average cost.\n" +
            "- Another buy on the same account is actually waiting for funds. If nothing is waiting, the order is left alone, because cancelling it would only churn orders.\n\n" +
            "It is placed again, called re-arming, when the price falls back to the higher of 4% over the level and 1% under your average cost. The two prices are kept apart on purpose so that a price hovering near one of them does not cancel and re-place the order over and over. A partly filled Buy Limit 1 is never cancelled.\n\n" +
            "Example: level $6.00, average cost $8.00. It stands down at $8.16 or higher and is placed again at $7.92 or lower. Between those prices it stays as it is, cancelled if it was stood down and resting if it was not."
        },
        {
            "Funds & Buys - How do the stand-down bands adapt to a stock?",
            "The four percentages (2% over cost, 8% over the level, 4% over the level, 1% under cost) are the base bands. You can change them in Settings under Funds & Loss-Level Buys.\n\n" +
            "- Volatility scaling widens all four for a stock that swings more than usual. NeuralArc takes the stock's average daily range (high minus low, as a share of the close) over the last 14 trading days and compares it with a typical 3%. A stock that moves 6% a day gets bands twice as wide; the widening is capped at 3 times and a calm stock keeps the base bands.\n" +
            "- The widened prices are the ones stated in the timeline entry, so you can see exactly what triggered it.\n" +
            "- The re-arm band is always kept below the stand-down band, whatever you type, so the order cannot flip back and forth.\n" +
            "- Stand-down can be switched off completely; a Buy Limit 1 that was stood down is then placed again."
        },
        {
            "Funds & Buys - Which waiting buy gets the money first?",
            "When several buys are waiting and the account cannot pay for all of them, the one closest to filling is funded first: the buy whose limit is nearest the current price, then the one that has waited longest.\n\n" +
            "- A buy that is further from filling does not take money a nearer one is waiting for, even if it happens to be polled first.\n" +
            "- A buy too big for the whole account reserves nothing, so one oversized buy cannot hold up all the others.\n" +
            "- You can switch this off in Settings, under Funds & Loss-Level Buys; buys are then funded in the order they are polled."
        },
        {
            "Funds & Buys - Where do I see what happened, and how do I get told about long waits?",
            "Select the strategy and read Rules Triggered. Next to the orders, the timeline shows:\n\n" +
            "- Waiting for funds: a buy that was held back, and why.\n" +
            "- Stood down: a Buy Limit 1 cancelled to free funds, with the price that triggered it, the thresholds, the funds freed, which buys needed them and the price at which it comes back.\n" +
            "- Re-armed: the price that brought it back.\n\n" +
            "In Settings, Funds & Loss-Level Buys also has Email After: one email when a Live buy has waited that many minutes for funds (30 by default, 0 turns it off). It is sent only if buy alerts are on under Communication. A long wait usually means more buys are open than the account can pay for.\n\n" +
            "These are NeuralArc's automatic order decisions, shown for your review; they are not a recommendation to buy or sell."
        },
        {
            "AI Provider - What happens when my OpenAI account runs out of credit?",
            "When OpenAI answers that the account has no credit left (insufficient_quota, or the billing hard limit), NeuralArc pauses all OpenAI calls for 30 minutes instead of sending one failing request per symbol on every scan.\n\n" +
            "- While paused, AI recommendations and Gap Rocket news analysis are skipped, and Settings, AI Provider shows OpenAI: Out of Credit with the time it will check again.\n" +
            "- After 30 minutes one call is let through as a check. If the account can pay, calls resume; if not, the pause starts again.\n" +
            "- After adding billing at platform.openai.com, click Test OpenAI Connection in Settings to resume at once.\n" +
            "- Entering a different API key is not affected by the old key's pause.\n\n" +
            "Trading itself never depends on AI: strategies keep running while OpenAI is paused."
        },
        {
            "Loss Harvesting - What is year-end loss harvesting and when does it appear?",
            "Selling a losing position realizes its loss, and realized losses offset realized gains, which lowers the tax owed on those gains. NeuralArc offers this in the last week of December (the 25th to the 31st).\n\n" +
            "- In the Live view, the first time you move the mouse on each of those days, a prompt opens by itself. If you dismiss it with Not Now it stays away until the next day. Nothing is ever sold without you clicking the button.\n" +
            "- You can open it yourself at any time of year, in Paper or Live: press Ctrl+Alt+H, click Harvest Losses at the bottom of Risk Analysis, use Portfolio Actions, Year-End Tax, Harvest Tax Losses, or type \"harvest\" in the command palette.\n" +
            "- Before it opens, NeuralArc reads about a year of price history for each losing stock and scores how worth holding it is (see Which losers does it sell?). This takes a few seconds per stock; Skip Analysis ranks the rest by loss size.\n" +
            "- The prompt lists your losing positions with their conviction and plan. The ones to sell start ticked; high-conviction ones start unticked. Select a row to see why. Tick or untick any row, choose a limit or market sell, and click the Harvest button to send one sell per ticked position.\n" +
            "- It also estimates, for each federal tax rate, the tax on this year's gains if you do not harvest, the tax if you do, and what you save. It updates as you tick and untick. State tax is not included.\n" +
            "- Set your federal tax bracket under Settings, Taxes, and the prompt shows that one savings figure instead of every rate.\n" +
            "- The prompt needs a realized gain to offset. If this year's net realized P&L is zero or negative, nothing is offered."
        },
        {
            "Loss Harvesting - What if a harvest sell has not filled?",
            "The position's status reads Pending Loss Harvest Fill until the sell fills.\n\n" +
            "- Harvest Tax Losses still lists it, unticked, and counts its loss against your gains so new sales do not go past them.\n" +
            "- Tick it to cancel the working order and sell again. Choose the market sell to get it filled.\n" +
            "- A loss counts for this year only if the sale fills before the last trading day closes."
        },
        {
            "Loss Harvesting - Can I buy a harvested stock back?",
            "Buying it back within 30 days makes it a wash sale: the loss cannot be deducted for now. NeuralArc warns but never blocks, and only for Live trading.\n\n" +
            "- Each symbol sold by Harvest is remembered for 30 days, even if you delete the closed position.\n" +
            "- When you start a strategy, buy more, promote to Live or place a batch of orders for one, a Wash Sale Warning asks you to Buy Anyway or Don't Buy.\n" +
            "- Buys placed automatically (running strategies and schedules) are not stopped or asked about. The position's Rules Triggered section shows a Wash sale line, and the log records it.\n" +
            "- Shares bought outside NeuralArc, or bought in the 30 days before the sale, are not checked."
        },
        {
            "Loss Harvesting - How does it avoid harvesting too much?",
            "The target is your net realized gain so far this year, which already has any losses you took earlier subtracted. The plan never recommends losers whose combined loss is above it, because losses past the gains do nothing for those gains.\n\n" +
            "- Losers are taken weakest conviction first. One too big for what is left is skipped and later ones are still considered, so the total gets close to the target without crossing it.\n" +
            "- Losses under $25 are never recommended: they save very little tax. They are listed unticked, so you can still tick them or use Select all.\n" +
            "- When you click the button the plan is checked again against current prices and fills. A position that has since recovered, been sold, or would push the total past your gains is left out, and the log says how many were.\n" +
            "- Every losing position with shares is listed, including one resting on its target sell, which is cancelled before selling. Positions already being sold by another order are left out.\n" +
            "- You can tick past your gains to sell more: every ticked position is then sold. The IRS lets up to $3,000 a year of net loss reduce other income, and the rest carries forward.\n\n" +
            "Wash-sale rule: if you buy the same stock back within 30 days of selling it at a loss (the IRS counts 30 days before and after), the loss is disallowed for now. Strategies that re-enter a symbol can trigger this, so keep them off these symbols for the period. NeuralArc does not check this for you, and this is not tax advice; ask a tax professional."
        },
        {
            "Loss Harvesting - Which losers does it sell, and which does it keep?",
            "It sells the losers least worth holding and keeps the strong ones, so a solid company that is only down from where you bought it is not sold just to book a tax loss a weaker stock can provide.\n\n" +
            "- Each losing stock gets a conviction score from 0 to 100, starting at 50, from its daily prices over the last year: whether it is above its 200-day average and that average is rising, the 50-day against the 200-day, its 6- and 12-month returns, how far below its 1-year high it is, RSI and MACD momentum, how volatile it is, and whether volume shows buyers accumulating or sellers distributing.\n" +
            "- 65 or more is high conviction: kept. 40 or less is low conviction. The rest are sold lowest score first, until this year's gains are covered.\n" +
            "- Every row says why, and lists each signal with the points it added or took away. The same reasons are written to the log for the positions sold.\n" +
            "- A stock without enough history, or when market data is not connected, is ranked by the size of its loss.\n\n" +
            "The score ranks your losers against each other from price history alone. It is not a forecast, a recommendation to buy or hold, or tax advice."
        },
        {
            "Strategies - What happens after a sell?",
            "The result depends on the rule and your strategy settings.\n\n" +
            "- Target sell and profit-hold exits can re-initiate the strategy when repeat cycle is enabled and the position is fully closed.\n" +
            "- Stop-loss and defensive close exits complete the cycle and do not auto-repeat.\n" +
            "- Manual sell exits can re-initiate only when repeat cycle is enabled.\n\n" +
            "If Alpaca still shows shares after an exit order, the grid should treat the strategy as still needing monitoring."
        },
        {
            "Application - What should I watch on the main screen?",
            "The main grid is the operator console.\n\n" +
            "- Stock Price, Shares, Avg Cost, Market Value, P&L and P&L % show current or completed position context. P&L % is the open profit or loss against what you paid, coloured green or red like P&L.\n" +
            "- The polling bar shows when the next rule check is due or when a broker request is in progress.\n" +
            "- TIF \u00b7 Days shows the order's time in force with how long the row has been on the grid, for example \"GTC \u00b7 12d\": 12 days since the strategy was added, whether it is still waiting to fill or already holding shares.\n" +
            "- Broker, Market, Trade Stream, CPU, Memory, and total Market Value are shown in the bottom status bar.\n\n" +
            "Rows with no position can still show latest price when available."
        },
        {
            "Application - What are the Sell buttons and Portfolio Actions?",
            "Each strategy row can show a Sell button when that strategy has an open position.\n\n" +
            "- Sell submits a manual limit sell for that strategy after confirmation.\n" +
            "- Portfolio Actions can sell profitable positions, all open positions, or losing positions after confirmation.\n" +
            "- Position All Sell Triggers places a GTC limit sell for each open position using that strategy's configured sell trigger price.\n" +
            "- Position all Sell Profit Threshold percentage converts active sell-trigger positions to profit-threshold mode using the trigger price as baseline and your chosen trailing pullback percent.\n" +
            "- Cancel Buy Orders lets you pick which buys to cancel (entry buys with no shares, loss-level buys, pending buys not yet placed: losing, gaining or no price yet) without closing open positions or sell orders.\n" +
            "- Pause Polling (Lifecycle) temporarily stops checking every position in the workspace you are viewing, or in every workspace from All Stocks. Orders already resting at the broker stay live, and the status bar shows Paused by you. Resume Polling starts again; restarting the app also resumes polling.\n" +
            "- Promote All to Live validates eligible paper strategies and creates live strategies using the same promotion rules as the row action (disabled while viewing Live mode).\n" +
            "- These actions use Alpaca and then refresh the grid and status values.\n\n" +
            "Review the confirmation dialog before submitting any sell action."
        },
        {
            "Application - How do Portfolio buy actions work?",
            "Portfolio buy actions are bulk order tools for reducing repeated row-by-row work.\n\n" +
            "- Average Down Losing Positions lists every losing open position in the current workspace scope and submits one manual buy order for each one you keep ticked.\n" +
            "- From a workspace tab, only that workspace is included. From the All tab, all visible workspaces are included and a Workspace column is shown.\n" +
            "- Untick any position to leave it out; Select all and Clear change the whole list at once. Each row previews the buy quantity and price the plan will submit.\n" +
            "- A position whose target sell is working can be averaged down. When the buy fills, that sell is cancelled, confirmed with the broker, and re-placed for the full new share count, repriced by the same profit margin over the new average cost.\n" +
            "- Greyed positions cannot take a buy right now, for example while a manual or loss-exit sell is working; the Note column says why. Cancel that sell to make the position selectable.\n" +
            "- Patient average-down places limit buys below each position's cached market price by your selected pullback percent.\n" +
            "- Immediate average-down sends market buys, prioritizing execution while accepting that the final fill can move.\n" +
            "- Double-down size buys the same share count already held for each symbol; Controlled add uses one fixed quantity per symbol.\n\n" +
            "Use these actions deliberately. Averaging down can lower average cost, but it also increases exposure to positions already moving against you."
        },
        {
            "Application - How do I read the stock chart?",
            "Click the chart button at the start of a row's actions, or right-click the row and choose Open Chart.\n\n" +
            "- The top panel shows one candle per trading day, six moving averages, labelled turning points, and this strategy's own plan as dashed lines: planned buys, your average cost, the stop-loss, the target and any order working now.\n" +
            "- Below it are RSI (how stretched buying or selling is), volume (how much conviction is behind a move), MACD (momentum) and accumulation/distribution (whether volume favours buyers or sellers).\n" +
            "- The guide on the right explains each part in plain language and says what it shows for this stock right now. Hover over the chart to read any day's values, and use 6M, 1Y, 3Y and All to change how much history is shown.\n\n" +
            "The chart uses live daily prices from Alpaca. Volume comes from the free IEX feed, which sees only part of all US trading, so compare the volume bars with each other rather than with other websites. The guide describes what the chart shows; it is not a recommendation to buy or sell."
        },
        {
            "Application - How do I read the Account Equity chart?",
            "It shows your Alpaca account's total value (cash plus every position) for the mode you are viewing; Paper and Live are kept separate. Pick a range under the chart: 1D, 1W, 1M to 12M, or All.\n\n" +
            "- 1D is today, one reading a minute while NeuralArc is connected. The change is measured from the previous close, drawn as the dashed line.\n" +
            "- Longer ranges use Alpaca's account history, including days when NeuralArc was not running. The change is measured from the close on the day the range starts. If your account is newer than the range, the chart says \"Since\" and the first date it has.\n" +
            "- The history is saved on this computer and refreshed about every 15 minutes while connected, so the last saved copy still shows when you are offline.\n\n" +
            "The change is the difference in account value, so money you deposit or withdraw during the range counts in it as well as trading gains and losses."
        },
        {
            "Application - What do the portfolio figures under the grid and in the bottom bar mean?",
            "Two places show these figures. The row under each workspace's grid covers that tab only, with its P&L (Realized, Total, Today, Win) followed by the figures below, and the tab name's tooltip adds unrealized P&L, open positions and the planned budget; it switches the moment you pick another tab. The upper bottom bar of the window totals every workspace. Both recalculate whenever the grid refreshes, so fills, new orders and price moves appear in both at once. Hover over any figure for its explanation.\n\n" +
            "- Market Value (bottom bar) is what the shares held now are worth at the latest price.\n" +
            "- Invested vs Upcoming compares what you actually paid for the shares you hold with what the buy orders still working at the broker will cost if they fill. Total adds the two: the money committed once those orders fill.\n" +
            "- Gaining and Losing count the held positions trading above or below their average cost, with their combined unrealized profit or loss. Paused positions count too, because they still move with the market.\n" +
            "- Pending Buy counts positions with a buy order that has not filled yet; Pending Sell counts positions with a sell order that has not filled yet, such as a target sell waiting for its price. A position with several working orders counts once."
        },
        {
            "Application - What emails does NeuralArc send?",
            "NeuralArc sends every email to your User Email. Choose which ones in Settings, under Communication.\n\n" +
            "- Trade alerts, for Live strategies: when a buy order is placed and waiting to fill, and when a sell order fills.\n" +
            "- Portfolio snapshots on US trading days, by default at 09:25 (5 minutes before the open), 09:40 (10 minutes after it), 12:00, 15:55 (5 minutes before the close) and 16:10 (10 minutes after it), US Eastern. Each time can be retimed or switched off, you can add more, and Send a Snapshot Now emails one straight away.\n" +
            "- Each snapshot has the bottom bar's totals across every workspace, a table of each workspace's figures, the Risk Dashboard's analysis (capital, open P&L, largest loser, concentration, open P&L by symbol, exposure and the risk advisories) and the broker reconciliation: whether NeuralArc's positions match what Alpaca holds.\n" +
            "- Snapshots are sent only while NeuralArc is running: a time missed by more than 3 minutes, because the app was closed or the computer asleep, is skipped rather than sent late.\n\n" +
            "The figures are NeuralArc's own strategy accounting for the mode you are viewing. The emails describe your positions; they are not a recommendation to buy or sell."
        },
        {
            "Application - What is Loss Harvesting in the Risk Dashboard?",
            "The Loss Harvesting section works out what booking your open losses would do to this year's tax bill, using this account's own trades.\n\n" +
            "- Booked losses first cancel gains you have already realised this year, then up to $3,000 comes off ordinary income, and anything left carries forward to later years.\n" +
            "- Short-term losses (held under a year) are listed first: they shield income taxed at ordinary rates rather than the lower long-term rate.\n" +
            "- Losses beyond what this year can use are listed separately, since booking them only builds a carry-forward.\n" +
            "- Wash sale: buying the same security back within 30 days either side of the sale disallows the loss. NeuralArc warns when a strategy would do this to you, because its loss-buy levels and repeat cycle buy the symbol back automatically. Switch those off before selling for tax reasons.\n\n" +
            "These figures are information drawn from your trades, not tax advice. Confirm with your CPA before selling: state rules, other accounts and your wider portfolio all matter."
        },
        {
            "Application - What does Minimize Loss Impact do?",
            "Right-click a position that is under water and choose Minimize Loss Impact. NeuralArc reads the last month of daily bars and builds a plan to work the loss down.\n\n" +
            "- The add is priced under the current market and never below the month's low, so the order can actually fill.\n" +
            "- The exit is the middle of the month's daily highs — a level the stock reached on about half the sessions — so the plan asks for an ordinary move, not a full recovery to your original cost.\n" +
            "- It shows how many shares the plan needs, what they cost, the new average cost, and whether the loss is cleared or only reduced. If the month's prices do not support a recovery, it says so instead of inventing a plan.\n" +
            "- The add is priced at today's low — a price the market has already paid today, so the limit can fill.\n" +
            "- Review and Execute opens an order ticket with that buy filled in: the shares the plan needs, the limit price, and the time in force from Settings. Change anything you like, then submit; cancel and nothing is sent. Only the buy is submitted — the plan's exit price is not placed for you, so set a sell trigger yourself if you want it working.\n\n" +
            "Averaging down puts more money into a position already losing. If the price keeps falling, the larger position loses faster — the dialog says so before you act."
        },
        {
            "Portfolio - How do I close a position smaller than one share?",
            "Use Portfolio Actions > Fractional Shares > Close Fractional Positions. NeuralArc trades whole shares, so these never appear as strategies.\n\n" +
            "- The list is read from the broker for the mode you are viewing, with each position's value and gain or loss, and the total for the ones ticked.\n" +
            "- Nothing is sent until you press Close Selected. Each is closed with a market order, so the final amount can differ.\n" +
            "- Fractions trade in regular market hours. A refused position is listed with the broker's reason.\n" +
            "- These closes are not strategy orders, so they do not appear in Trade History or realized P&L. Use Alpaca's statements for tax records."
        },
        {
            "Application - What are pending scanner buy actions?",
            "Pending scanner rows are recommendations that have been saved locally but have not yet submitted the base limit buy order.\n\n" +
            "- Place Limit Buy for All Pending Positions submits base limit buys for every pending recommendation in the current scope.\n" +
            "- Place Limit Buy for Losing Pending Positions targets amber pending rows where the planned base buy is above the cached current price.\n" +
            "- Readjust Losing Pending Base Buy Positions lowers amber pending base-buy limits so those rows are ready for placement.\n" +
            "- Place Limit Buy for Gaining Pending Positions targets green pending rows where the planned base buy is below the cached current price.\n" +
            "- Clean Up Grids (under Clean Up Grids) is the one clean-up, with a count beside each kind so you see what a tick will touch. Finished trades (completed, stopped, failed or expired, holding nothing) are archived: they leave the grids and every fill stays in Trade History. Rows holding nothing at the broker (active in name and recorded as bought, but no shares and no order, shown as \"No shares held at the broker\") are permanently deleted, including their fills in Trade History and realized P&L, and start unticked. Rows that never reached the broker (recommendations never placed, rows you cancelled yourself, invalid records) are deleted, and start unticked because deleting cannot be undone. A row holding shares, or with a working broker order, is never included, no broker order is cancelled and nothing is sold.\n" +
            "- Cancel Buy Orders can also remove losing, gaining or no-price pending buys, and removes only the matching unsubmitted pending recommendations.\n\n" +
            "If a row already placed a broker order, use the pending order cancel actions instead of cleanup."
        },
        {
            "Application - How do I reposition a stock from Trade History?",
            "From the Trade History tab, right-click the row and use Position -> Reposition Stock.\n\n" +
            "This opens the strategy dialog prefilled with base-buy-ready defaults so you can confirm or adjust and submit a new base limit buy strategy."
        },
        {
            "Application - What does Kill Switch do?",
            "Kill Switch is for stopping strategy activity quickly.\n\n" +
            "- It pauses active strategies.\n" +
            "- It stops polling countdowns.\n" +
            "- It saves the updated local state.\n\n" +
            "It does not automatically liquidate positions. Use Portfolio Actions or the row Sell button if you want to submit sell orders."
        },
        {
            "Application - What should I do if Trade Stream shows an error?",
            "Trade Stream is the Alpaca WebSocket connection that delivers order and trade updates.\n\n" +
            "- If the bottom status bar Stream item shows error, click the Reconnect link beside it.\n" +
            "- If reconnect fails, the app shows the stream error in a dialog.\n" +
            "- Open Settings, verify Alpaca credentials, and save if the error mentions authorization or missing credentials.\n" +
            "- Check your internet connection if the error looks like a network timeout or dropped connection.\n\n" +
            "Polling still helps reconcile strategy state, but reconnecting the stream restores faster order update handling."
        },
        {
            "Settings - What do I need before using the app?",
            "You need an Alpaca account and API credentials.\n\n" +
            "- Use Paper credentials first to validate the app flow without real money.\n" +
            "- Paste the key and secret into Settings and verify the connection.\n" +
            "- Save Settings before expecting changes to affect the running app.\n\n" +
            "Unsaved Settings changes are not applied."
        },
        {
            "Settings - What are market-hours controls?",
            "The app can reduce broker API usage when markets are closed.\n\n" +
            "- Auto pause polling when market is closed pauses strategy evaluation outside tradable sessions.\n" +
            "- Extended-hours trading allows eligible orders during pre-market and after-hours windows.\n" +
            "- When extended hours is off, only regular market hours are considered tradable for automated polling.\n\n" +
            "Manual limit buy placement is still allowed after hours; Alpaca decides whether the order is accepted."
        },
        {
            "Live Trading - How should I move from simulation to live?",
            "Live trading is intentionally explicit.\n\n" +
            "- Switch the app connection to Live mode only when live trading is enabled and credentials are verified.\n" +
            "- Use Preview Live Promotion to review the paper strategy, checklist, P&L, and account state.\n" +
            "- Promote to Live creates a live copy and archives the paper strategy after the live base order succeeds.\n\n" +
            "Do not treat paper results as a guarantee of live results."
        }
    };

    private static final String[][] TECHNICAL_FAQS = {
        {
            "Strategy Engine - How are rules evaluated?",
            "Each strategy is evaluated as a state machine.\n\n" +
            "- Base buy starts the cycle.\n" +
            "- Buy Level 1 waits for the base buy to fully fill.\n" +
            "- Buy Level 2 waits for Buy Level 1 to fully fill.\n" +
            "- Stop loss, target sell, profit hold, optional loss exit, and manual exit are handled as separate stages.\n" +
            "- Partial fills do not advance staged buy rules.\n\n" +
            "Rule evaluation is logged so you can see which rules were satisfied, skipped, or not satisfied."
        },
        {
            "Polling - How does timing work?",
            "Polling is per strategy and runs off the Swing UI thread.\n\n" +
            "- The grid animation follows the configured polling interval.\n" +
            "- While a broker call is in flight, the grid shows Polling.\n" +
            "- When the market is closed and auto-pause is enabled, closed-market checks are throttled to reduce API usage.\n" +
            "- UI rendering reads cached snapshots rather than calling Alpaca from table renderers.\n\n" +
            "This keeps the UI responsive while strategies continue to be evaluated in the background."
        },
        {
            "Market Data - How are prices shown when the market is closed?",
            "The app refreshes visible stock prices in batches where possible.\n\n" +
            "- Positions are loaded by account mode, Paper or Live.\n" +
            "- Latest prices can be fetched in one multi-symbol call per mode.\n" +
            "- Cached position snapshots are then used by the grid, selected position panel, and status summaries.\n\n" +
            "This avoids one broker request per table cell."
        },
        {
            "Scan History - Where can I review previous scanner runs?",
            "Dedicated scanner workspaces keep a local scan history so you can review what happened after a run.\n\n" +
            "- Each workspace stores scan results separately, so Gap Rocket, ORB Engine, Dip Hunter, VWAP Desk, and Swing Vault stay isolated.\n" +
            "- History helps explain why a run produced recommendations, produced no candidates, or skipped symbols.\n" +
            "- Scheduled scans and manual scans can both leave useful context for later troubleshooting.\n\n" +
            "Use scan history with the event log: history shows the run outcome, while the log explains detailed accept/reject reasons."
        },
        {
            "Alpaca - Which APIs are involved?",
            "The app uses Alpaca Trading APIs for account, orders, open orders, positions, and request IDs.\n\n" +
            "It also uses Alpaca market data for latest prices and Auto Analyze historical candles.\n\n" +
            "Recent Alpaca X-Request-ID values are persisted locally and can be attached to support requests so issues are easier to trace."
        },
        {
            "Trade Stream - What does the stream status mean?",
            "Trade Stream shows the WebSocket lifecycle.\n\n" +
            "- Connecting means the stream is opening.\n" +
            "- Authorized means Alpaca accepted authentication.\n" +
            "- Listening means trade updates are subscribed.\n" +
            "- Trade update means the app received an order event.\n" +
            "- Error means the stream failed and the bottom status bar provides a Reconnect link.\n\n" +
            "Streaming events update local order state and trigger a background position refresh for the affected symbol. If reconnect fails, the app displays the WebSocket error so you can correct credentials or connectivity."
        },
        {
            "Persistence - Where is state stored?",
            "The app stores strategy state locally so it can recover after restart.\n\n" +
            "- Strategies, orders, and execution events are stored in the local application database.\n" +
            "- App settings are stored locally and loaded only after Save.\n" +
            "- Local state is reconciled with Alpaca open positions and orders on startup.\n\n" +
            "This local-first model is why the app can restore strategies instead of starting empty every time."
        },
        {
            "Security - How are credentials handled?",
            "API keys and secrets are saved locally and protected before being persisted.\n\n" +
            "- They are not added to telemetry events.\n" +
            "- They are not included in support emails.\n" +
            "- Support diagnostics can include logs and Alpaca request IDs, but not secrets.\n\n" +
            "Use Paper credentials for initial testing and keep Live credentials separate."
        },
        {
            "Telemetry and Support - What gets sent?",
            "Telemetry is operational and opt-in.\n\n" +
            "- It is intended for app reliability and workflow events.\n" +
            "- Contact, bug, and feature request emails are sent through the configured Mailjet support flow.\n" +
            "- Bug reports can attach recent logs and recent Alpaca request IDs.\n\n" +
            "Customer email from Settings is used for reply/copy behavior, not as an unverified Mailjet sender."
        },
        {
            "Updates - How does software update checking work?",
            "Check for Updates reads the configured GitHub latest release URL.\n\n" +
            "- The app compares the installed version with the latest release tag.\n" +
            "- If a newer release is available, it opens the matching installer asset for your platform.\n" +
            "- macOS and Windows packages are attached to GitHub Releases as downloadable assets.\n\n" +
            "The app does not silently replace itself while running."
        },
        {
            "System Behavior - What happens during sleep or shutdown?",
            "If the computer sleeps, active Java timers and network streams stop running until the machine wakes.\n\n" +
            "After wake, the app resumes, reconnects, and reconciles with Alpaca.\n\n" +
            "For continuous operation, keep the machine awake and connected."
        }
    };

    private static final String[][] STRATEGY_PLAYBOOK_FAQS = {
        {
            "Strategy Workspaces - What are the built-in strategies?",
            "Smart Picks ships several dedicated scanners, each living in its own workspace tab with its own grid.\n\n" +
            "- Gap Rocket: premarket gap-up momentum.\n" +
            "- ORB Engine: Opening Range Breakout (ORB) — breakouts of the session's opening range.\n" +
            "- Dip Hunter: pullback bounces in strong names.\n" +
            "- VWAP Desk: intraday mean-reversion around the Volume-Weighted Average Price (VWAP).\n" +
            "- Swing Vault: multi-day swing setups on the daily chart.\n\n" +
            "Each scanner uses live Alpaca market data only and builds a recommendation list for review. Nothing is " +
            "traded automatically unless you choose Analyze & Execute or schedule an auto-execute run. The entries below " +
            "explain what each strategy means, how it works, when to act, what to understand, and the risk involved."
        },
        {
            "Gap Rocket - Premarket gap-up momentum",
            "What it means: Gap Rocket looks for stocks opening sharply higher than the prior close on heavy premarket interest.\n\n" +
            "How it works: It ranks the strongest premarket gappers from live data and tracks opening-range, breakout-retest, " +
            "or VWAP (Volume-Weighted Average Price) pullback entries in the morning grid.\n\n" +
            "When to act: Around the open, when a ranked candidate confirms its setup. Gap Rocket is a fast morning strategy, " +
            "so candidates can change quickly in the first minutes of trading.\n\n" +
            "Important to understand: Defaults are intentionally broad so the scanner can show candidates instead of staying empty. " +
            "News catalyst is optional by default; enable News Catalyst Required only when you want live news/AI confirmation to be a hard gate. " +
            "If the grid still shows no rows, check the event log for filter reasons such as spread too wide, missing live bars, or score below minimum.\n\n" +
            "Risk: Gaps are volatile and can reverse hard ('gap and crap'). Use the stop loss, size positions small, and do not " +
            "chase a move that has already run far from your planned entry."
        },
        {
            "ORB Engine (Opening Range Breakout) - Opening-range breakouts",
            "What it means: ORB stands for Opening Range Breakout. It captures the high and low of the first 5, 15, or 30 minutes, " +
            "then trades a break above that range.\n\n" +
            "How it works: ORB Engine measures the opening range from live Alpaca data and arms long breakout entries once the " +
            "range has closed, ranking live breakout candidates in its grid.\n\n" +
            "When to act: After your chosen opening-range window closes and price breaks the range high. Acting before the range " +
            "completes means there is no confirmed level yet.\n\n" +
            "Important to understand: The range length you pick changes the trade — a 5-minute range triggers earlier and noisier, " +
            "a 30-minute range is slower but steadier.\n\n" +
            "Risk: Breakouts can be false and snap back into the range. Keep the stop just inside the range and accept that some " +
            "breakouts will fail; do not widen the stop to avoid being wrong."
        },
        {
            "Dip Hunter - Pullback bounces in strong names",
            "What it means: Dip Hunter buys controlled pullbacks in stocks that are still in an uptrend, expecting a bounce.\n\n" +
            "How it works: It scans strong, up-trending names that have eased back from a recent high, scores the best bounce " +
            "setups on live data, and tracks planned entries in its grid.\n\n" +
            "When to act: When a strong name has pulled back into the configured range and the trend is still intact. Acting on a " +
            "name whose trend has already broken defeats the strategy.\n\n" +
            "Important to understand: Defaults now use a broad pullback range and manual-review confirmation so the scanner can surface more candidates. " +
            "Tighten Minimum Pullback %, Maximum Pullback %, trend filter, or bounce confirmation when you want fewer, stricter ideas. " +
            "If a run is empty, the event log usually says whether symbols were too shallow, too deep, below price minimum, or missing enough daily history.\n\n" +
            "Risk: A 'dip' can become a sustained downtrend. The stop loss protects against a pullback that keeps falling; honour " +
            "it rather than averaging down into weakness."
        },
        {
            "VWAP Desk (Volume-Weighted Average Price) - Intraday mean-reversion around VWAP",
            "What it means: VWAP is the Volume-Weighted Average Price, the day's fair-value line. VWAP Desk buys a stock trading " +
            "at a discount below its intraday VWAP, expecting it to revert back toward that line.\n\n" +
            "How it works: It scans still-strong names stretched below VWAP, confirms the broader uptrend (50/200-day moving " +
            "averages) and relative volume, and plans an entry with VWAP itself as the target.\n\n" +
            "When to act: Intraday, during the regular session, when a quality name is meaningfully below VWAP but not breaking " +
            "down. It is not a premarket or after-hours setup.\n\n" +
            "Important to understand: The Minimum/Maximum Discount % bounds separate a tradeable stretch from an outright " +
            "breakdown. Reversion is an expectation, not a guarantee — sometimes price keeps falling.\n\n" +
            "Risk: A discount below VWAP can deepen if the stock is genuinely weak. Respect the stop loss and the maximum-discount " +
            "filter so a mean-reversion buy does not turn into catching a falling knife."
        },
        {
            "Swing Vault - Multi-day swing setups on the daily chart",
            "What it means: Swing Vault holds positions across several sessions. It buys strong, up-trending stocks that have " +
            "pulled back to a rising moving-average support zone on the daily chart, aiming for a swing back toward the recent high.\n\n" +
            "How it works: Because the hold is multi-day, it works on daily bars rather than intraday ticks. It confirms the daily " +
            "uptrend (price above the 50-day, and optionally the 200-day, moving average, or the full 20/50/200 stack aligned), " +
            "measures the pullback from the recent swing high, checks that the entry sits near rising support, and plans a target " +
            "back toward that high with a stop below support. Scheduled runs scan once per trading day.\n\n" +
            "When to act: During the regular session when a confirmed uptrend has pulled back into the configured range near " +
            "support. Because it is a swing strategy, you are planning a hold of days to weeks, not minutes.\n\n" +
            "Important to understand: Defaults are broad enough to include smaller pullbacks and lower-priced names, while still requiring price above the 50-day moving average. " +
            "Raise the trend filter to ABOVE_MA_50_AND_200 or STACKED_UPTREND when you want stricter swing candidates. " +
            "Swing Vault holds overnight and over weekends, so confirm there is no earnings report inside your intended hold window.\n\n" +
            "Risk: Overnight and weekend gaps can move price past your stop before it can act, so a daily stop is not a guaranteed " +
            "exit price. Size positions for a multi-day hold, keep risk per trade small, and avoid holding through known events " +
            "unless that is your intent."
        },
        {
            "Strategy Workspaces - Why do duplicate symbols behave differently by tab?",
            "Duplicate-symbol checks are scoped by workspace and mode.\n\n" +
            "- The same ticker can exist in different strategy workspaces when your settings allow multiple strategies for the same symbol.\n" +
            "- A duplicate in Gap Rocket does not automatically block a separate Swing Vault or Dip Hunter plan.\n" +
            "- Paper and Live strategies remain separate even when the ticker is the same.\n\n" +
            "This lets you test different playbooks for the same stock while still keeping each strategy's orders, history, and workspace counts separate."
        },
        {
            "Strategies - Scheduling and auto-execute",
            "Each dedicated scanner can run manually or on an autonomous schedule.\n\n" +
            "- Analyze now builds a recommendation list without trading.\n" +
            "- Analyze & Execute arms trades from the recommendations immediately.\n" +
            "- Schedule runs the scan automatically at its set time on trading days, optionally auto-executing after each scan.\n\n" +
            "NeuralArc is a local desktop console, so the app must be running at the scheduled time — there is no cloud cron. " +
            "Schedules are saved locally and restored after a restart, and weekends and US market holidays are skipped " +
            "automatically. Start in paper mode and review behavior before enabling auto-execute or live trading."
        }
    };

    private static final String[][] STRATEGY_DIALOG_GUIDE = {
        {
            "Add New Stock Strategy - What is this dialog for?",
            "Use Add New Stock Strategy to create or edit a rule-based plan for one stock.\n\n" +
            "- Current Strategy is where you enter the actual values the app will monitor.\n" +
            "- Auto Analyze is a helper that can calculate suggested values from market data.\n" +
            "- Saving the strategy stores the configuration locally and makes it available in the main grid.\n\n" +
            "Auto Analyze recommendations are never traded automatically. Review the values before saving."
        },
        {
            "Current Strategy - Identity and mode fields",
            "These fields define what the strategy belongs to and how it should be executed.\n\n" +
            "- Symbol: The stock ticker, such as TSLA, AAPL, or QCOM. Symbols are normalized to uppercase.\n" +
            "- Paper trading mode: Keeps the strategy in simulation mode with Alpaca paper credentials.\n" +
            "- Promote to Live: Creates a live copy only after a live promotion preview and confirmation.\n\n" +
            "Paper and Live strategies are kept separate so switching app mode does not silently convert saved strategies."
        },
        {
            "Current Strategy - Base buy fields",
            "Base buy is the first entry rule for the strategy.\n\n" +
            "- Base Buy Price: The limit price where the first buy order should be placed.\n" +
            "- Base Buy Quantity: The number of shares to buy at the base price.\n" +
            "- Polling Interval: How often the app checks the strategy rules when polling is active.\n\n" +
            "Use a realistic polling interval. Very aggressive intervals can increase API usage and system load."
        },
        {
            "Risk Controls - Stop loss",
            "Stop loss is the defensive exit rule.\n\n" +
            "- Enable Stop Loss: Turns stop-loss monitoring on or off.\n" +
            "- Stop Loss Price: The limit area where the app should attempt to exit when price moves against the strategy.\n\n" +
            "Disabling stop loss removes an important risk control. Only do that when you have another exit plan."
        },
        {
            "Risk Controls - Auto Adjust Risk and Stop Loss",
            "Auto Adjust Risk helps resize strategy risk before you save or apply a plan.\n\n" +
            "- It can adjust staged buy levels and stop-loss planning from the configured risk assumptions.\n" +
            "- Use it when a recommendation looks directionally useful but the position size or stop is too aggressive for your account.\n" +
            "- Review every adjusted value before saving; the tool changes the plan, not the market risk.\n\n" +
            "This is a planning aid. It does not guarantee that Alpaca fills the order at the planned level or that the stop exits at the expected price."
        },
        {
            "Profit Controls - Sell Trigger",
            "Sell Trigger is a local application-side profit rule.\n\n" +
            "- Enable Sell Trigger: Monitors price during polling and places a sell only after the trigger price is reached.\n" +
            "- Sell Trigger Price: The price where the app should submit the configured sell order.\n\n" +
            "Enabling Sell Trigger does not place an Alpaca sell order immediately. Manual selling remains available."
        },
        {
            "Profit Controls - Automatic Stop Sell",
            "Automatic Stop Sell places broker-side protection only after profit activation is reached.\n\n" +
            "- Profit Activation Type: Percentage gain or fixed dollar gain from the current average entry price.\n" +
            "- Profit Activation Value: The gain required before the app submits Alpaca trailing stop protection.\n" +
            "- Broker Trailing Type and Value: The Alpaca trailing stop distance after activation.\n\n" +
            "The app checks for existing local and Alpaca sell orders before submitting a new trailing stop."
        },
        {
            "Risk Controls - Loss Buy Levels",
            "Loss Buy Levels are optional staged buys below the base buy.\n\n" +
            "- Enable Loss Buy Levels: Allows staged buy rules to run.\n" +
            "- Loss Buy 1 Price and Quantity: First additional buy level after the base buy fills.\n" +
            "- Loss Buy 2 Price and Quantity: Second additional buy level after Loss Buy 1 fills.\n\n" +
            "These rules can reduce average cost, but they also increase position size and risk."
        },
        {
            "Profit Hold Option",
            "Profit Hold can delay the final sell so the strategy can try to capture more upside.\n\n" +
            "- Enable Profit Hold: Turns trailing profit behavior on.\n" +
            "- Profit Activation Type and Value: The threshold where Profit Hold starts trailing.\n" +
            "- Profit hold type: Choose percent trailing or fixed amount trailing.\n" +
            "- Percent trailing: Exits after price pulls back by the configured percent from the observed high.\n" +
            "- Fixed amount trailing: Exits after price pulls back by the configured dollar amount.\n\n" +
            "Profit Hold is application-side. It does not require Sell Trigger to be enabled, and manual selling remains available."
        },
        {
            "Profit Controls - Strategy Selection",
            "Only one automated Profit Control strategy can be active at a time.\n\n" +
            "- Sell Trigger sells when the configured trigger price is reached.\n" +
            "- Automatic Stop Sell places Alpaca trailing protection after profit activation.\n" +
            "- Profit Hold trails locally after profit activation.\n\n" +
            "Manual selling is always available regardless of the selected automated strategy."
        },
        {
            "Auto Analyze - Inputs",
            "Auto Analyze uses market data to generate decision-support values.\n\n" +
            "- Symbol: The ticker to analyze.\n" +
            "- Months back: How much historical data to inspect for range and long-term calculations.\n" +
            "- Intraday interval: The intraday candle interval used for today's snapshot and near-term context.\n" +
            "- Run Auto Analyze: Fetches data and refreshes the recommendation sections.\n\n" +
            "A valid Alpaca connection is required for live market and historical data."
        },
        {
            "Auto Analyze - Today's Snapshot",
            "Today's Snapshot gives quick market context before you apply recommendations.\n\n" +
            "- Stock Price: Latest reliable price available from market data.\n" +
            "- Open: Today's opening price when available.\n" +
            "- High So Far: Highest price seen so far today.\n" +
            "- Low So Far: Lowest price seen so far today.\n" +
            "- Close: Most recent confirmed close when available.\n\n" +
            "Use this section to understand whether a recommendation is close to the current market."
        },
        {
            "Auto Analyze - Recommendation sections",
            "Short-Term, High Risk Short-Term, and Long-Term recommendations generate strategy values without saving them.\n\n" +
            "- Base Buy Price: Suggested entry price.\n" +
            "- Buy Level 1 and Buy Level 2: Suggested staged entries when Loss Buy Levels are enabled.\n" +
            "- Stop Loss: Suggested risk boundary.\n" +
            "- Sell Price and Targets: Suggested profit targets.\n" +
            "- Confidence Score: A 0 to 100 score based on trend, volume, risk/reward, and market mode.\n" +
            "- Recommendation: BUY, WATCH, or AVOID.\n\n" +
            "Apply to Current Strategy copies values into the Current Strategy tab, but it does not save or place trades."
        }
    };

    private static final String[][] SETTINGS_DIALOG_GUIDE = {
        {
            "Settings - What is this dialog for?",
            "Settings controls account connection, app mode, telemetry, market-hours behavior, and local data options.\n\n" +
            "- Changes are staged while the dialog is open.\n" +
            "- Save applies the changes to the running app.\n" +
            "- Cancel closes the dialog without applying unsaved changes.\n\n" +
            "This prevents accidental mode or credential changes from affecting the grid before you save."
        },
        {
            "User Email",
            "User Email identifies who is contacting support and where replies should go.\n\n" +
            "- Contact Us, Bug Report, and Request New Feature include this email in the support message body.\n" +
            "- Support emails are sent through the app's configured support sender.\n" +
            "- The customer email is not used as an unverified Mailjet sender.\n\n" +
            "Keep this current if you want support responses to reach the right inbox."
        },
        {
            "Alpaca API Details",
            "These fields connect NeuralArc to Alpaca.\n\n" +
            "- Broker: Selects the broker integration. Alpaca is the current trading integration.\n" +
            "- Application mode: Selects Paper or Live connection mode for the app session.\n" +
            "- API key: Alpaca API key for the selected mode.\n" +
            "- API secret: Alpaca API secret for the selected mode.\n" +
            "- Verify Connection: Confirms that the selected credentials can reach Alpaca.\n\n" +
            "Use different Paper and Live API keys. Live mode should be enabled only when you intend to trade live."
        },
        {
            "Save Credentials Locally",
            "This option controls whether Alpaca credentials are stored on this machine.\n\n" +
            "- Enabled: Credentials are saved locally so the app can reconnect after restart.\n" +
            "- Disabled: You may need to enter credentials again later.\n\n" +
            "Credentials should never be shared in logs, telemetry, or support messages."
        },
        {
            "Telemetry",
            "Telemetry is for app reliability and operational diagnostics.\n\n" +
            "- Enable telemetry: Allows the app to publish anonymized operational events.\n" +
            "- Endpoint: The configured telemetry destination.\n\n" +
            "Telemetry does not include API keys or secrets, and it remains opt-in."
        },
        {
            "Trading Hours",
            "Trading Hours controls how the app behaves around market sessions.\n\n" +
            "- Auto pause polling when market is closed: Reduces API usage by pausing rule evaluation outside tradable sessions.\n" +
            "- Enable extended-hours trading: Allows eligible Alpaca orders to include extended-hours behavior.\n" +
            "- Allow multiple strategies for the same symbol: Lets you create more than one strategy for the same ticker.\n\n" +
            "Manual limit orders can still be placed when markets are closed. Polling is what gets reduced."
        },
        {
            "Data Management and Reset Options",
            "Settings also includes maintenance actions for local app state.\n\n" +
            "- Reset can clear locally saved app data depending on the option selected.\n" +
            "- Reload or reconciliation actions restore local strategy context from Alpaca where supported.\n" +
            "- These tools are intended for recovery, cleanup, and support-guided troubleshooting.\n\n" +
            "Review reset confirmations carefully because local state changes can affect what the grid restores."
        }
    };

    private static final String[][] OTHER_DIALOG_GUIDE = {
        {
            "Preview Live Promotion",
            "Preview Live Promotion is the review gate before a paper strategy becomes live.\n\n" +
            "- It shows the strategy values that will be cloned to Live.\n" +
            "- It shows realized and unrealized P&L context where available.\n" +
            "- It lets you choose whether paper positions should be closed or kept.\n" +
            "- Promote to Live creates the live strategy only after confirmation.\n\n" +
            "The paper strategy is archived after successful live promotion so the two modes remain clear."
        },
        {
            "Contact Us",
            "Contact Us is for general customer support.\n\n" +
            "- Your configured customer email is included in the message details.\n" +
            "- The app uses the support email flow to send the message.\n" +
            "- Keep the message concise and include the symbol or workflow if the question is strategy-specific.\n\n" +
            "Do not paste API secrets into support messages."
        },
        {
            "Submit Bug",
            "Submit Bug is for reporting problems in the app.\n\n" +
            "- The app can include useful diagnostic context such as recent logs and Alpaca request IDs.\n" +
            "- Request IDs help trace Alpaca API calls when support investigates an issue.\n" +
            "- Secrets and API keys should not be included.\n\n" +
            "Use this when something fails, looks incorrect, or does not match Alpaca."
        },
        {
            "Request New Feature",
            "Request New Feature is for product ideas and workflow improvements.\n\n" +
            "- Describe what you are trying to accomplish.\n" +
            "- Include the trading workflow, strategy type, or setting that would benefit.\n" +
            "- The app packages the request with your customer email for follow-up.\n\n" +
            "Clear use cases are easier to prioritize than broad feature names."
        },
        {
            "First Run Onboarding",
            "First Run Onboarding appears for new users and explains the minimum setup path.\n\n" +
            "- Create or prepare an Alpaca account.\n" +
            "- Add API credentials in Settings.\n" +
            "- Start in simulation mode.\n" +
            "- Add a strategy and review how the grid reports status.\n\n" +
            "After completion or skip, onboarding is not shown again unless local app state is reset."
        },
        {
            "About Dialog",
            "About shows app identity and version information.\n\n" +
            "- App name and logo confirm the running product.\n" +
            "- Version information helps support match reports to a release.\n" +
            "- Legal and product metadata may be shown depending on the build.\n\n" +
            "Use About when checking whether an update installed successfully."
        }
    };

    public HelpDialog(JFrame owner) {
        super(owner, "Help & FAQ", true);
        DialogCloseActions.bindEscapeToClose(this);
        setLayout(new BorderLayout(0, 0));
        getContentPane().setBackground(CONTENT_BG);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Customer Benefits", buildFaqScrollPane(CUSTOMER_FAQS));
        tabs.addTab("Technical Highlights", buildFaqScrollPane(TECHNICAL_FAQS));
        tabs.addTab("Strategy Playbook", buildFaqScrollPane(STRATEGY_PLAYBOOK_FAQS));
        tabs.addTab("Strategy Dialog", buildFaqScrollPane(STRATEGY_DIALOG_GUIDE));
        tabs.addTab("Settings Dialog", buildFaqScrollPane(SETTINGS_DIALOG_GUIDE));
        tabs.addTab("Other Dialogs", buildFaqScrollPane(OTHER_DIALOG_GUIDE));
        add(tabs, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        footer.setBackground(CONTENT_BG);
        footer.setBorder(new EmptyBorder(12, 24, 16, 24));
        JButton close = new JButton("Close");
        DialogButtonStyles.apply(close, "icons/close.svg");
        close.addActionListener(e -> setVisible(false));
        footer.add(close);
        add(footer, BorderLayout.SOUTH);

        DialogSizing.packAndFitTall(this, 760, 560);
        setLocationRelativeTo(owner);
    }

    private JPanel buildFaqPanel(String title, String body) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        TitledBorder border = BorderFactory.createTitledBorder(title);
        border.setTitleFont(HEADING_FONT);
        border.setTitleColor(SECTION_TITLE_FG);
        panel.setBorder(BorderFactory.createCompoundBorder(
                border,
                new EmptyBorder(12, 14, 14, 14)
        ));

        JTextArea text = new JTextArea(body);
        text.setEditable(false);
        text.setOpaque(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setFont(BODY_FONT);
        text.setForeground(BODY_FG);
        text.setCaretColor(BODY_FG);
        text.setBorder(new EmptyBorder(0, 2, 0, 2));

        panel.add(text, BorderLayout.CENTER);
        return panel;
    }

    private JScrollPane buildFaqScrollPane(String[][] faqs) {
        JPanel content = new JPanel();
        content.setBackground(CONTENT_BG);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(new EmptyBorder(18, 24, 18, 24));

        for (String[] faq : faqs) {
            content.add(buildFaqPanel(faq[0], faq[1]));
            content.add(Box.createVerticalStrut(14));
        }

        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setBackground(CONTENT_BG);
        scroll.getViewport().setBackground(CONTENT_BG);
        return scroll;
    }
}
