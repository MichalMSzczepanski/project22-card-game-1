package io.github.michalmszczepanski.project22_card_game_1.web;

import io.github.michalmszczepanski.project22_card_game_1.game.Game;
import io.github.michalmszczepanski.project22_card_game_1.game.GameProperties;
import io.github.michalmszczepanski.project22_card_game_1.game.GameStatus;
import io.github.michalmszczepanski.project22_card_game_1.game.Player;
import io.github.michalmszczepanski.project22_card_game_1.game.Ranking;
import io.github.michalmszczepanski.project22_card_game_1.game.Round;
import io.github.michalmszczepanski.project22_card_game_1.game.Submission;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Flattens the live {@link Game} state into exactly what the Thymeleaf template
 * needs for the requesting player, so the view has no game-rule logic of its own.
 */
public record GameViewModel(
        String gameId,
        GameStatus status,
        int roundNumber,
        int totalRounds,
        String questionCardText,
        Long questionCardId,
        List<PlayerRow> players,
        boolean inGame,
        boolean isLeader,
        boolean hasSubmitted,
        List<HandCard> hand,
        List<RankTarget> rankTargets,
        List<RankOption> rankOptions,
        List<RevealRow> reveal,
        boolean canStart,
        boolean autoRefresh,
        List<String> winnerNicknames,
        boolean familyMode,
        List<PlayerRow> finalStandings,
        int secondsLeft,
        int answeredCount,
        int answerersTotal,
        int rankedCount,
        int ranksNeededTotal,
        String justLeftNickname,
        boolean justLeftWasKick,
        int pollIntervalSeconds,
        boolean isAdmin,
        String adminNickname,
        boolean hasAdmin,
        boolean canTakeOverAdmin,
        boolean canAdvanceRound,
        boolean waitingToJoinNextRound,
        boolean canUseBlankCard,
        int maxBlankCardLength,
        boolean canSwapHand,
        Integer targetScore,
        String easterEggText,
        String announcementBanner
) {

    public record PlayerRow(String id, String nickname, int points, boolean leader, boolean me, int colorIndex) {
    }

    /** Count of `.player-color-N` CSS classes in theme.css — avatar colors cycle through this many. */
    private static final int PLAYER_COLOR_COUNT = 10;

    public record HandCard(Long id, String text) {
    }

    public record RankTarget(String submissionId, String cardText) {
    }

    public record RankOption(int position, int points) {
    }

    /**
     * rank/points are 0 when a round timed out before the leader placed this submission.
     * cardId is null for a "pusta karta" (blank card) submission — there's no Card to report.
     */
    public record RevealRow(String authorNickname, String cardText, int rank, int points, Long cardId) {
    }

    public static GameViewModel of(Game game, String currentPlayerId, GameProperties properties,
                                    boolean blankCardFeatureEnabled, String announcementBanner) {
        Round round = game.getCurrentRound();
        Optional<Player> me = Optional.ofNullable(currentPlayerId).flatMap(game::findPlayer).filter(p -> !p.isLeft());

        List<Player> activePlayers = game.activePlayers();
        List<PlayerRow> players = IntStream.range(0, activePlayers.size())
                .mapToObj(i -> {
                    Player p = activePlayers.get(i);
                    return new PlayerRow(
                            p.getId(),
                            p.getNickname(),
                            p.getPoints(),
                            round != null && round.getLeader().getId().equals(p.getId()),
                            me.isPresent() && me.get().getId().equals(p.getId()),
                            i % PLAYER_COLOR_COUNT + 1);
                })
                .toList();

        boolean isLeader = me.isPresent() && round != null && round.getLeader().getId().equals(me.get().getId());
        boolean hasSubmitted = me.isPresent() && round != null && round.hasSubmitted(me.get());
        boolean waitingToJoinNextRound = me.isPresent() && round != null
                && me.get().getJoinedAtRound() != null
                && me.get().getJoinedAtRound().equals(round.getNumber());

        List<HandCard> hand = List.of();
        boolean canUseBlankCard = false;
        boolean canSwapHand = false;
        List<RankTarget> rankTargets = List.of();
        List<RankOption> rankOptions = List.of();
        List<RevealRow> reveal = List.of();

        if (me.isPresent() && round != null) {
            Player player = me.get();

            if (game.getStatus() == GameStatus.ANSWERING && !isLeader && !hasSubmitted) {
                hand = player.getHand().stream().map(c -> new HandCard(c.getId(), c.getText())).toList();
            }

            canUseBlankCard = game.getStatus() == GameStatus.ANSWERING && !isLeader && !hasSubmitted
                    && !player.isUsedBlankCard() && blankCardFeatureEnabled;
            canSwapHand = game.getStatus() == GameStatus.ANSWERING && !isLeader && !hasSubmitted
                    && !player.isUsedHandSwap();

            if (game.getStatus() == GameStatus.RANKING && isLeader) {
                rankTargets = round.unrankedSubmissions().stream()
                        .map(s -> new RankTarget(s.getId(), s.text()))
                        .toList();
                rankOptions = IntStream.rangeClosed(1, round.podiumSize(properties.scoring().podiumSize()))
                        .filter(rank -> !round.usedRanks().contains(rank))
                        .mapToObj(rank -> new RankOption(rank, Round.pointsForRank(rank, properties.scoring().podiumPoints())))
                        .toList();
            }
        }

        if (round != null && game.getStatus() == GameStatus.REVEALED) {
            reveal = round.getSubmissions().stream()
                    .map(s -> {
                        Long cardId = s.getCard() == null ? null : s.getCard().getId();
                        return rankingFor(round, s)
                                .map(r -> new RevealRow(s.getAuthor().getNickname(), s.text(),
                                        r.getRank(), Round.pointsForRank(r.getRank(), properties.scoring().podiumPoints()), cardId))
                                .orElseGet(() -> new RevealRow(s.getAuthor().getNickname(), s.text(), 0, 0, cardId));
                    })
                    .toList();
        }

        boolean waitingForMyAction =
                (game.getStatus() == GameStatus.ANSWERING && !isLeader && !hasSubmitted)
                        || (game.getStatus() == GameStatus.RANKING && isLeader && !rankTargets.isEmpty());
        // Kept polling on FINISHED too (not just pre-game phases) so a "Zagraj jeszcze raz" from the
        // admin can carry everyone else's still-open tab straight into the new game (GameController#view).
        boolean autoRefresh = !waitingForMyAction;

        List<String> winners = List.of();
        List<PlayerRow> finalStandings = List.of();
        if (game.getStatus() == GameStatus.FINISHED) {
            int max = game.activePlayers().stream().mapToInt(Player::getPoints).max().orElse(0);
            winners = game.activePlayers().stream()
                    .filter(p -> p.getPoints() == max)
                    .sorted(Comparator.comparing(Player::getNickname))
                    .map(Player::getNickname)
                    .toList();
            List<Player> sortedByPoints = game.activePlayers().stream()
                    .sorted(Comparator.comparingInt(Player::getPoints).reversed())
                    .toList();
            finalStandings = IntStream.range(0, sortedByPoints.size())
                    .mapToObj(i -> {
                        Player p = sortedByPoints.get(i);
                        return new PlayerRow(p.getId(), p.getNickname(), p.getPoints(), false,
                                me.isPresent() && me.get().getId().equals(p.getId()), i % PLAYER_COLOR_COUNT + 1);
                    })
                    .toList();
        }

        int answerersTotal = game.answerersInOrder().size();
        int answeredCount = round == null ? 0 : round.getSubmissions().size();
        // The leader only places the podium (top N, or fewer submissions than that).
        int ranksNeededTotal = round == null ? 0 : round.podiumSize(properties.scoring().podiumSize());
        int rankedCount = round == null ? 0 : round.getRankings().size();

        int secondsLeft = 0;
        if (round != null) {
            int timeoutSeconds = game.getStatus() == GameStatus.ANSWERING
                    ? game.effectiveAnswerSeconds(properties.timeouts().answerSeconds())
                    : game.getStatus() == GameStatus.RANKING
                    ? game.effectiveRankingSeconds(properties.timeouts().rankingSeconds())
                    : game.getStatus() == GameStatus.REVEALED ? properties.timeouts().revealSeconds() : -1;
            if (timeoutSeconds >= 0) {
                long elapsed = Duration.between(round.getPhaseStartedAt(), Instant.now()).getSeconds();
                secondsLeft = (int) Math.max(0, timeoutSeconds - elapsed);
            }
        }

        String justLeftNickname = null;
        boolean justLeftWasKick = false;
        if (game.getLastLeftNickname() != null
                && Duration.between(game.getLastLeftAt(), Instant.now()).getSeconds() < properties.timeouts().leaveBannerSeconds()) {
            justLeftNickname = game.getLastLeftNickname();
            justLeftWasKick = game.isLastLeftWasKick();
        }

        String easterEggText = null;
        if (game.getLastEasterEggText() != null
                && Duration.between(game.getLastEasterEggAt(), Instant.now()).getSeconds() < properties.timeouts().leaveBannerSeconds()) {
            easterEggText = game.getLastEasterEggText();
        }

        boolean isAdmin = me.isPresent() && game.isAdmin(me.get().getId());
        String adminNickname = game.getAdminPlayerId() == null ? null
                : game.findPlayer(game.getAdminPlayerId()).map(Player::getNickname).orElse(null);
        boolean canTakeOverAdmin = me.isPresent() && !game.hasAdmin();
        boolean canAdvanceRound = game.getStatus() == GameStatus.REVEALED
                && (secondsLeft == 0 || isLeader);

        return new GameViewModel(
                game.getId(),
                game.getStatus(),
                round == null ? 0 : round.getNumber(),
                game.getTotalRounds(),
                round == null ? null : round.getQuestionCard().getText(),
                round == null ? null : round.getQuestionCard().getId(),
                players,
                me.isPresent(),
                isLeader,
                hasSubmitted,
                hand,
                rankTargets,
                rankOptions,
                reveal,
                game.getStatus() == GameStatus.LOBBY && game.activePlayers().size() >= properties.players().min(),
                autoRefresh,
                winners,
                game.isFamilyMode(),
                finalStandings,
                secondsLeft,
                answeredCount,
                answerersTotal,
                rankedCount,
                ranksNeededTotal,
                justLeftNickname,
                justLeftWasKick,
                properties.pollIntervalSeconds(),
                isAdmin,
                adminNickname,
                game.hasAdmin(),
                canTakeOverAdmin,
                canAdvanceRound,
                waitingToJoinNextRound,
                canUseBlankCard,
                properties.maxBlankCardLength(),
                canSwapHand,
                game.getTargetScore(),
                easterEggText,
                announcementBanner
        );
    }

    private static Optional<Ranking> rankingFor(Round round, Submission submission) {
        return round.getRankings().stream()
                .filter(r -> r.getSubmission().getId().equals(submission.getId()))
                .findFirst();
    }
}
