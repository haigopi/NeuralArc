package com.neuralarc.ui;

import com.neuralarc.model.Position;
import com.neuralarc.model.PauseReason;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.util.BrokerOrderStatusUtil;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

final class PortfolioActionsSupport {
    List<ManagedStrategy> filterTargets(List<ManagedStrategy> strategies, Scope scope) {
        List<ManagedStrategy> targets = new ArrayList<>();
        for (ManagedStrategy entry : strategies) {
            if (scope.matches(entry)) {
                targets.add(entry);
            }
        }
        return targets;
    }

    List<ManagedStrategy> filterTargets(List<ManagedStrategy> strategies, BulkAction action) {
        List<ManagedStrategy> targets = new ArrayList<>();
        for (ManagedStrategy entry : strategies) {
            if (action.matches(entry)) {
                targets.add(entry);
            }
        }
        return targets;
    }

    String buildConfirmationMessage(Scope scope, List<ManagedStrategy> targets) {
        return buildConfirmationMessage(scope.confirmHeading(targets.size()), targets, scope.confirmDetail());
    }

    String buildConfirmationMessage(BulkAction action, List<ManagedStrategy> targets) {
        return buildConfirmationMessage(action.confirmHeading(targets.size()), targets, action.confirmDetail());
    }

    private String buildConfirmationMessage(String heading, List<ManagedStrategy> targets, String detail) {
        String symbols = targets.stream()
                .limit(6)
                .map(entry -> entry.strategy.symbol())
                .collect(Collectors.joining(", "));
        String ellipsis = targets.size() > 6 ? ", ..." : "";
        return "<html><body style='width:360px'>"
                + "<b>" + heading + "</b><br><br>"
                + "Symbols: " + symbols + ellipsis + "<br><br>"
                + detail
                + "</body></html>";
    }

    String buildResultMessage(Scope scope, BatchResult result) {
        return buildResultMessage(scope.menuLabel(), "Submitted", result);
    }

    String buildResultMessage(BulkAction action, BatchResult result) {
        return buildResultMessage(action.menuLabel(), action.resultSuccessLabel(), result);
    }

    String buildResultMessage(String label, String successLabel, BatchResult result) {
        StringBuilder sb = new StringBuilder("<html><body style='width:360px'>");
        sb.append("<b>").append(label).append("</b><br><br>");
        sb.append(successLabel).append(": ").append(result.successes().size());
        if (!result.successes().isEmpty()) {
            sb.append("<br>").append(String.join(", ", result.successes()));
        }
        if (!result.skipped().isEmpty()) {
            sb.append("<br><br><b>Skipped:</b><br>").append(String.join("<br>", result.skipped()));
        }
        if (!result.failures().isEmpty()) {
            sb.append("<br><br><b>Failed:</b><br>").append(String.join("<br>", result.failures()));
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    record BatchResult(List<String> successes, List<String> failures, List<String> skipped) {
        BatchResult(List<String> successes, List<String> failures) {
            this(successes, failures, List.of());
        }

        BatchResult {
            successes = successes == null ? List.of() : List.copyOf(successes);
            failures = failures == null ? List.of() : List.copyOf(failures);
            skipped = skipped == null ? List.of() : List.copyOf(skipped);
        }
    }

    enum Scope {
        PROFITABLE("Sell Profitable Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && position.unrealizedPnl().compareTo(BigDecimal.ZERO) > 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Sell " + count + " profitable position(s)?";
            }

            @Override
            String emptyMessage() {
                return "There are no profitable open positions to sell.";
            }

            @Override
            String confirmDetail() {
                return "Each strategy will submit a manual limit sell using its latest broker price."
                        + "<br>Strategies configured to repeat after exit can re-initiate after the position fully closes.";
            }
        },
        ALL_OPEN("Sell All Open Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && entry.cachedPosition().getTotalShares() > 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Sell all " + count + " open position(s)?";
            }

            @Override
            String emptyMessage() {
                return "There are no open positions to sell.";
            }

            @Override
            String confirmDetail() {
                return "Each strategy will submit a manual limit sell using its latest broker price."
                        + "<br>Use this when you want to flatten all currently open positions with limit orders.";
            }
        },
        LOSS_ONLY("Sell Losing Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && position.unrealizedPnl().compareTo(BigDecimal.ZERO) < 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Sell " + count + " losing position(s)?";
            }

            @Override
            String emptyMessage() {
                return "There are no losing open positions to sell.";
            }
            @Override
            String confirmDetail() {
                return "Each strategy will submit a manual limit sell using its latest broker price."
                        + "<br>Use this to place limit exits only for positions currently in loss.";
            }
        },
        LOSS_ONLY_MARKET("Sell All Losing Positions at Market Value") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && position.unrealizedPnl().compareTo(BigDecimal.ZERO) < 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Sell " + count + " losing position(s) at market?";
            }

            @Override
            String emptyMessage() {
                return "There are no losing open positions to sell at market.";
            }

            @Override
            String confirmDetail() {
                return "Each strategy will submit a manual market sell for immediate market execution."
                        + "<br>Final fill prices can vary from quotes due to market movement and liquidity.";
            }
        },
        PROFITABLE_MARKET("Sell All Profitable Positions at Market Value") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && position.unrealizedPnl().compareTo(BigDecimal.ZERO) > 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Sell " + count + " profitable position(s) at market?";
            }

            @Override
            String emptyMessage() {
                return "There are no profitable open positions to sell at market.";
            }

            @Override
            String confirmDetail() {
                return "Each strategy will submit a manual market sell for immediate market execution."
                        + "<br>Final fill prices can vary from quotes due to market movement and liquidity.";
            }
        },
        POSITION_ALL_SELL_TRIGGERS("Position All Sell Triggers") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && entry.strategy.targetSellEnabled()
                        && entry.strategy.targetSellPrice().compareTo(BigDecimal.ZERO) > 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Place GTC sell triggers for " + count + " open position(s)?";
            }

            @Override
            String emptyMessage() {
                return "There are no open positions with active sell triggers.";
            }

            @Override
            String confirmDetail() {
                return "Each strategy will place a GTC manual limit sell at its configured sell trigger price."
                        + "<br>Existing open orders for each symbol are canceled before placing the new trigger order.";
            }
        };

        private final String menuLabel;

        Scope(String menuLabel) {
            this.menuLabel = menuLabel;
        }

        abstract boolean matches(ManagedStrategy entry);

        abstract String confirmHeading(int count);

        abstract String emptyMessage();

        abstract String confirmDetail();

        String menuLabel() {
            return menuLabel;
        }

        String dialogTitle() {
            return menuLabel;
        }

        String logPrefix() {
            return "[" + menuLabel + "]";
        }
    }

    enum BulkAction {
        RESUME_ALL("Resume All") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isResumeEligible(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Resume " + count + " paused/canceled strategy(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Matching paused strategies will be resumed for monitoring/execution using their mode-specific service."
                        + "<br>For market-closed suppression, strategies are resumed with safe market-close behavior.";
            }

            @Override
            String emptyMessage() {
                return "There are no paused or canceled strategies to resume.";
            }

            @Override
            String resultSuccessLabel() {
                return "Resumed";
            }
        },
        CANCEL_BUY_ORDERS("Cancel Buy Orders") {
            @Override
            boolean matches(ManagedStrategy entry) {
                for (CancelBuyOrdersSelection.Kind kind : CancelBuyOrdersSelection.Kind.values()) {
                    if (kind.matcher().matches(entry)) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel buys for " + count + " strategy(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Only the buys you ticked are cancelled. Open positions, sell orders and stop losses are not closed.";
            }

            @Override
            String emptyMessage() {
                return "There are no buy orders or pending buy recommendations to cancel.";
            }
        },
        CHANGE_SHARES_AND_TIME_IN_FORCE("Change Shares & Time In Force") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return SharesAndTimeInForceTargets.isTarget(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Change shares and time in force for " + count + " unfilled entry(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Entries working at the broker are cancelled and placed again with the new values.";
            }

            @Override
            String emptyMessage() {
                return "There are no unfilled entries in this view to change. Positions already holding shares"
                        + " are not changed here.";
            }

            @Override
            String resultSuccessLabel() {
                return "Updated";
            }
        },
        CANCEL_UNFILLED_ENTRY_BUYS("Cancel Unfilled Entry Limit Buys") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.hasUnfilledEntryBuy(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel the unfilled entry limit buy for " + count + " position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Only entry buys that have not filled at all are cancelled: positions you just added whose first"
                        + " limit buy is still waiting.<br>Positions already holding shares, and their loss-level buys,"
                        + " are not touched.<br>Matching strategies are paused and can be restarted with Place Limit Buy Again.";
            }

            @Override
            String emptyMessage() {
                return "There are no positions waiting on an unfilled entry limit buy.";
            }
        },
        CANCEL_STOP_LOSSES("Cancel All Stop Losses") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.hasCancelableStopLoss(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel the stop loss on " + count + " strategy(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Stop-loss monitoring is switched off and any stop-loss sell working at the broker is cancelled,"
                        + " so these positions keep running with <b>no automatic downside protection</b>."
                        + "<br>The shares, entry orders, target sells and profit holds are left exactly as they are."
                        + "<br>Re-arm a stop loss by editing the strategy.";
            }

            @Override
            String emptyMessage() {
                return "No strategy currently has a stop loss armed or working.";
            }

            @Override
            String resultSuccessLabel() {
                return "Stop loss canceled";
            }
        },
        CANCEL_LOSS_LEVEL_BUYS("Cancel Loss-Level Limit Buys") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.hasPendingLossLevelBuy(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel the working loss-level buy for " + count + " held position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Only the averaging-down buys (loss buy levels 1 and 2) working below a held position are cancelled."
                        + "<br>The shares stay open and keep their stop loss and profit rules; entry buys are not touched.";
            }

            @Override
            String emptyMessage() {
                return "There are no held positions with a working loss-level buy.";
            }
        },
        PLACE_PENDING_BASE_BUYS("Place Pending Base Buys") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return entry != null
                        && entry.strategy != null
                        && PendingBaseBuyPlacementSupport.isPendingBaseBuyPlacement(entry.strategy);
            }

            @Override
            String confirmHeading(int count) {
                return "Place base limit buy orders for " + count + " pending strategy recommendation(s)?";
            }

            @Override
            String confirmDetail() {
                return "Matching pending recommendations and manual additions will submit their pending base buy limit order."
                        + "<br>If the base buy limit is above today's low, it is lowered to 10% below today's low before submission.";
            }

            @Override
            String emptyMessage() {
                return "There are no pending recommendations or manual additions waiting to place base buy orders.";
            }

            @Override
            String resultSuccessLabel() {
                return "Placed";
            }
        },
        AVERAGE_LOSING_POSITIONS("Average Down Losing Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                if (!PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && !PortfolioActionMatchers.isAverageDownIntoTargetSell(entry)) {
                    return false;
                }
                Position position = entry.cachedPosition();
                return position.getTotalShares() > 0
                        && position.unrealizedPnl().compareTo(BigDecimal.ZERO) < 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Average down " + count + " losing open position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Each matching losing position will submit one manual buy order using the execution and sizing plan you selected."
                        + "<br>Use this when you intentionally want to lower average cost on positions currently below entry.";
            }

            @Override
            String emptyMessage() {
                return "There are no losing open positions to average.";
            }

            @Override
            String resultSuccessLabel() {
                return "Submitted";
            }
        },
        PLACE_AMBER_PENDING_BASE_BUYS("Place Limit Buy for Losing Pending Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return pendingBuyDirection(entry) == OrbPendingBaseBuyRowStyler.PriceDirection.RED_ABOVE_MARKET;
            }

            @Override
            String confirmHeading(int count) {
                return "Place base limit buy orders for " + count + " losing pending position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Red pending rows have a base-buy limit above the cached current stock price."
                        + "<br>Matching pending recommendations will submit their base buy limit order.";
            }

            @Override
            String emptyMessage() {
                return "There are no losing pending positions waiting to place limit buys.";
            }

            @Override
            String resultSuccessLabel() {
                return "Placed";
            }
        },
        READJUST_AMBER_PENDING_BASE_BUYS("Readjust Losing Pending Base Buy Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return pendingBuyDirection(entry) == OrbPendingBaseBuyRowStyler.PriceDirection.RED_ABOVE_MARKET;
            }

            @Override
            String confirmHeading(int count) {
                return "Readjust base buy limits for " + count + " losing pending position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Red pending rows have a base-buy limit above the cached current stock price."
                        + "<br>Matching pending recommendations will be recalculated to a lower base-buy limit so they are ready for placement.";
            }

            @Override
            String emptyMessage() {
                return "There are no losing pending positions eligible for base-buy readjustment.";
            }

            @Override
            String resultSuccessLabel() {
                return "Readjusted";
            }
        },
        PLACE_GREEN_PENDING_BASE_BUYS("Place Limit Buy for Gaining Pending Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return pendingBuyDirection(entry) == OrbPendingBaseBuyRowStyler.PriceDirection.GREEN_GAINER;
            }

            @Override
            String confirmHeading(int count) {
                return "Place base limit buy orders for " + count + " gaining pending position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Green pending rows have a base-buy limit below the cached current stock price."
                        + "<br>Matching pending recommendations will submit their base buy limit order.";
            }

            @Override
            String emptyMessage() {
                return "There are no gaining pending positions waiting to place limit buys.";
            }

            @Override
            String resultSuccessLabel() {
                return "Placed";
            }
        },
        CLEAN_UP_GRIDS("Clean Up Grids") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return CleanUpGridsSelection.classify(entry).isPresent();
            }

            @Override
            String confirmHeading(int count) {
                return "Clean " + count + " row(s) off the grids?";
            }

            @Override
            String confirmDetail() {
                return "Finished and empty rows are archived and keep their history; rows that never reached the broker are deleted.";
            }

            @Override
            String emptyMessage() {
                return "There is nothing to clean up: no finished, empty or never-placed rows.";
            }

            @Override
            String resultSuccessLabel() {
                return "Cleaned";
            }
        },
        CLEAN_PENDING_AND_CANCELED("Clean Pending and Cancelled Rows") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isCleanableGridRow(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Delete " + count + " pending and cancelled row(s)?";
            }

            @Override
            String confirmDetail() {
                return "Clears both kinds of row that sit in the grid without doing anything: those waiting to place"
                        + " a base buy, and those cancelled by you and waiting for a manual restart."
                        + "<br>They are permanently deleted locally. A row holding shares, or with a working broker"
                        + " order, is never included.";
            }

            @Override
            String emptyMessage() {
                return "There are no pending or cancelled rows to clean.";
            }

            @Override
            String resultSuccessLabel() {
                return "Deleted";
            }
        },
        CANCEL_AMBER_PENDING_BUYS("Cancel Losing Pending Buys") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return pendingBuyDirection(entry) == OrbPendingBaseBuyRowStyler.PriceDirection.RED_ABOVE_MARKET;
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel " + count + " losing pending buy recommendation(s)?";
            }

            @Override
            String confirmDetail() {
                return "Losing rows have a base-buy limit above the cached current stock price."
                        + "<br>Only unsubmitted pending recommendations are removed; broker orders and positions are not affected.";
            }

            @Override
            String emptyMessage() {
                return "There are no losing pending buy recommendations to cancel.";
            }

            @Override
            String resultSuccessLabel() {
                return "Canceled";
            }
        },
        CANCEL_GREEN_PENDING_BUYS("Cancel Gaining Pending Buys") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return pendingBuyDirection(entry) == OrbPendingBaseBuyRowStyler.PriceDirection.GREEN_GAINER;
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel " + count + " gaining pending buy recommendation(s)?";
            }

            @Override
            String confirmDetail() {
                return "Gaining rows have a base-buy limit below the cached current stock price."
                        + "<br>Only unsubmitted pending recommendations are removed; broker orders and positions are not affected.";
            }

            @Override
            String emptyMessage() {
                return "There are no gaining pending buy recommendations to cancel.";
            }

            @Override
            String resultSuccessLabel() {
                return "Canceled";
            }
        },
        CANCEL_OTHER_PENDING_BUYS("Cancel Pending Buys With No Price Yet") {
            @Override
            boolean matches(ManagedStrategy entry) {
                if (entry == null || entry.strategy == null
                        || !PendingBaseBuyPlacementSupport.isPendingBaseBuyPlacement(entry.strategy)) {
                    return false;
                }
                OrbPendingBaseBuyRowStyler.PriceDirection direction = pendingBuyDirection(entry);
                return direction != OrbPendingBaseBuyRowStyler.PriceDirection.RED_ABOVE_MARKET
                        && direction != OrbPendingBaseBuyRowStyler.PriceDirection.GREEN_GAINER;
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel " + count + " pending buy recommendation(s) with no price yet?";
            }

            @Override
            String confirmDetail() {
                return "These rows have no losing or gaining label because the current price is unavailable or equals the limit."
                        + "<br>Only unsubmitted pending recommendations are removed; broker orders and positions are not affected.";
            }

            @Override
            String emptyMessage() {
                return "There are no pending buy recommendations without a price to cancel.";
            }

            @Override
            String resultSuccessLabel() {
                return "Canceled";
            }
        },
        CANCEL_PENDING_LIMIT_SELLS("Cancel All Pending Limit Sells") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.hasCancelablePendingLimitSell(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Cancel pending limit sell orders for " + count + " cancelable strategy(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Only pending limit sell orders will be canceled. Open positions remain open."
                        + "<br>Matching strategies return to waiting-for-next-rule evaluation.";
            }

            @Override
            String emptyMessage() {
                return "There are no strategies with cancelable pending limit sell orders.";
            }
        },
        REMOVE_CLOSED_POSITIONS("Remove All Closed Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isClosedPosition(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Remove " + count + " closed position(s) from the active grids?";
            }

            @Override
            String confirmDetail() {
                return "Matching strategies hold no shares, so their trade is finished. Failed rows are included;"
                        + " a buy order still working for one is cancelled at the broker before it is archived."
                        + "<br>They are archived: the rows leave the active grids and every fill stays in Trade History."
                        + "<br>A closed strategy set to repeat its cycle will not re-arm once archived.";
            }

            @Override
            String emptyMessage() {
                return "There are no closed positions to remove from the active grids.";
            }

            @Override
            String resultSuccessLabel() {
                return "Archived";
            }
        },
        REMOVE_INACTIVE_LIST("Remove Inactive List") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isRemovableInactive(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Remove " + count + " completed/canceled strategy(ies) from Current Strategies?";
            }

            @Override
            String confirmDetail() {
                return "Matching strategies will be archived and removed from the Current Strategies tab."
                        + "<br>They remain available in repository/history records.";
            }

            @Override
            String emptyMessage() {
                return "There are no completed or canceled strategies to remove from Current Strategies.";
            }

            @Override
            String resultSuccessLabel() {
                return "Archived";
            }
        },
        CLEAN_ALL_EXPIRED("Clean All Expired") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isExpired(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Clean " + count + " expired strategy(ies) from Current Strategies?";
            }

            @Override
            String confirmDetail() {
                return "Matching expired strategies will be archived and removed from the Current Strategies tab."
                        + "<br>History records remain available.";
            }

            @Override
            String emptyMessage() {
                return "There are no expired strategies to clean from Current Strategies.";
            }

            @Override
            String resultSuccessLabel() {
                return "Archived";
            }
        },
        CLEAN_INVALID("Clean Invalid Strategies") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isInvalidLocalRecord(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Delete " + count + " invalid local strategy record(s)?";
            }

            @Override
            String confirmDetail() {
                return "Invalid records no longer match an open Alpaca order or broker position."
                        + "<br>They will be permanently deleted from local strategy history.";
            }

            @Override
            String emptyMessage() {
                return "There are no invalid local strategy records to clean.";
            }

            @Override
            String resultSuccessLabel() {
                return "Deleted";
            }
        },
        CLEAN_ARCHIVED_POSITIONS("Clean Archived Positions") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return entry != null && entry.strategy != null
                        && (entry.strategy.status() == StrategyStatus.ARCHIVED
                        || entry.strategy.status() == StrategyStatus.STOPPED);
            }

            @Override
            String confirmHeading(int count) {
                return "Permanently delete " + count + " archived past position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Deletes past positions that were cancelled or archived after a failure and never bought or"
                        + " sold a share, with their orders and events.<br><b>Trade History is not deleted</b>: any"
                        + " position with a fill is kept.<br><b>Nothing showing in the grids is deleted</b>: active,"
                        + " paused and pending rows are untouched, as is anything with an order still working."
                        + "<br>This clears these records across <b>all workspaces</b> of the current mode, which keeps"
                        + " the database smaller and lookups faster.";
            }

            @Override
            String emptyMessage() {
                return "There are no archived past positions to clean.";
            }

            @Override
            String resultSuccessLabel() {
                return "Deleted";
            }
        },
        CLEAN_TRADE_HISTORY("Clean Trade History") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isTradeHistoryRecord(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Delete " + count + " trade history record(s)?";
            }

            @Override
            String confirmDetail() {
                return "Archived, completed, failed, and stopped strategy history will be permanently removed locally."
                        + "<br>Active and paused current strategies are not deleted.";
            }

            @Override
            String emptyMessage() {
                return "There are no trade history records to clean.";
            }

            @Override
            String resultSuccessLabel() {
                return "Deleted";
            }
        },
        DELETE_ALL_PAPER_MODE_ENTRIES("Delete All Paper Mode Entries") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return entry != null
                        && entry.strategy != null
                        && entry.strategy.mode() == com.neuralarc.model.StrategyMode.PAPER;
            }

            @Override
            String confirmHeading(int count) {
                return "Permanently delete " + count + " PAPER mode strategy entr(ies)?";
            }

            @Override
            String confirmDetail() {
                return "This permanently removes all local PAPER strategy entries, orders, and execution events."
                        + "<br>LIVE strategies are never included."
                        + "<br>Broker paper positions are not sold by this cleanup action.";
            }

            @Override
            String emptyMessage() {
                return "There are no PAPER mode entries to delete.";
            }

            @Override
            String resultSuccessLabel() {
                return "Deleted";
            }
        },
        REPOSITION_EXPIRED("Reposition Expired") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return PortfolioActionMatchers.isExpired(entry);
            }

            @Override
            String confirmHeading(int count) {
                return "Reposition " + count + " expired strategy(ies)?";
            }

            @Override
            String confirmDetail() {
                return "Matching expired strategies will be reactivated and submit a fresh base limit buy order."
                        + "<br>Strategies with open positions or open orders are skipped for safety.";
            }

            @Override
            String emptyMessage() {
                return "There are no expired strategies eligible for reposition.";
            }

            @Override
            String resultSuccessLabel() {
                return "Repositioned";
            }
        },
        PROMOTE_ALL_TO_LIVE("Promote All to Live") {
            @Override
            boolean matches(ManagedStrategy entry) {
                return entry != null
                        && entry.strategy != null
                        && StrategyPromotionEligibility.canPromoteToLive(entry.strategy);
            }

            @Override
            String confirmHeading(int count) {
                return "Promote " + count + " paper strategy(ies) to LIVE?";
            }

            @Override
            String confirmDetail() {
                return "Each eligible paper strategy will be validated with the existing live promotion rules."
                        + "<br>Successful promotions create LIVE strategies and archive the paper copies.";
            }

            @Override
            String emptyMessage() {
                return "There are no eligible paper strategies to promote.";
            }
        },
        POSITION_SELL_PROFIT_THRESHOLD_PERCENTAGE("Position all Sell Profit Threshold percentage") {
            @Override
            boolean matches(ManagedStrategy entry) {
                Position position = entry.cachedPosition();
                BigDecimal baseBuy = entry.strategy.baseBuyLimitPrice();
                BigDecimal sellTrigger = entry.strategy.targetSellPrice();
                return PortfolioActionMatchers.isEligibleForManualSell(entry)
                        && position.getTotalShares() > 0
                        && entry.strategy.targetSellEnabled()
                        && sellTrigger != null
                        && baseBuy != null
                        && sellTrigger.compareTo(BigDecimal.ZERO) > 0
                        && baseBuy.compareTo(BigDecimal.ZERO) > 0
                        && sellTrigger.compareTo(baseBuy) > 0;
            }

            @Override
            String confirmHeading(int count) {
                return "Convert sell triggers to profit threshold mode for " + count + " open position(s)?";
            }

            @Override
            String confirmDetail() {
                return "Each matching strategy keeps its sell trigger price as the profit threshold baseline."
                        + "<br>The chosen trailing pullback percent is then applied for profit-hold exits.";
            }

            @Override
            String emptyMessage() {
                return "There are no open positions with active sell triggers eligible for profit-threshold conversion.";
            }

            @Override
            String resultSuccessLabel() {
                return "Updated";
            }
        };

        private final String menuLabel;

        BulkAction(String menuLabel) {
            this.menuLabel = menuLabel;
        }

        abstract boolean matches(ManagedStrategy entry);

        abstract String confirmHeading(int count);

        abstract String confirmDetail();

        abstract String emptyMessage();

        String resultSuccessLabel() {
            return "Succeeded";
        }

        String menuLabel() {
            return menuLabel;
        }

        String dialogTitle() {
            return menuLabel;
        }

        String logPrefix() {
            return "[" + menuLabel + "]";
        }

        private static OrbPendingBaseBuyRowStyler.PriceDirection pendingBuyDirection(ManagedStrategy entry) {
            if (entry == null || entry.strategy == null
                    || !PendingBaseBuyPlacementSupport.isPendingBaseBuyPlacement(entry.strategy)) {
                return null;
            }
            return OrbPendingBaseBuyRowStyler.priceDirection(entry.strategy, entry.cachedPosition());
        }
    }
}
