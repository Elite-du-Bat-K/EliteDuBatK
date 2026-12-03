package fr.umontpellier.iut.discordbot.services;

import fr.umontpellier.iut.discordbot.Bot;
import fr.umontpellier.iut.discordbot.config.ConfigStructure;
import fr.umontpellier.iut.discordbot.database.dataobjects.DirectoryCategory;
import fr.umontpellier.iut.discordbot.database.dataobjects.DirectoryEntry;
import fr.umontpellier.iut.discordbot.database.repositories.DirectoryRepository;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the whole directory displayed in the configured contact channel.
 * The bot's own messages in that channel are edited in place, so a refresh
 * does not spam the channel with new messages.
 */
public class DirectoryChannelPublisher {
	private static final Color EMBED_COLOR = new Color(47, 128, 237);
	// Discord limits: 4096 chars per embed description, 6000 chars and 10 embeds per message.
	private static final int MAX_DESCRIPTION_LENGTH = 4000;
	private static final int MAX_MESSAGE_LENGTH = 5800;
	private static final int MAX_EMBEDS_PER_MESSAGE = 10;
	private static final int MAX_LINE_DESCRIPTION_LENGTH = 300;
	private static final int HISTORY_SCAN_LIMIT = 100;

	private final Logger logger = LoggerFactory.getLogger(DirectoryChannelPublisher.class);
	private final Bot bot;
	private final DirectoryRepository directoryRepository;
	// Single thread: refreshes run one after the other and may block on Discord calls.
	private final ExecutorService executor = Executors.newSingleThreadExecutor();

	public DirectoryChannelPublisher(Bot bot, DirectoryRepository directoryRepository) {
		this.bot = bot;
		this.directoryRepository = directoryRepository;
	}

	public void refresh() {
		this.executor.submit(() -> {
			try {
				this.doRefresh();
			} catch (Exception e) {
				this.logger.error("Failed to refresh the contact channel", e);
			}
		});
	}

	private void doRefresh() {
		String channelId = this.bot.getConfig().get().getChannelId(ConfigStructure.SystemChannel.CONTACT_CHANNEL);
		boolean hasChannelId = (channelId != null && !channelId.isBlank());
		TextChannel channel = null;

		if (hasChannelId) {
			channel = this.bot.getJda().getChannelById(TextChannel.class, channelId);
		}

		if (!hasChannelId) {
			this.logger.warn("No {} configured; skipping contact list", ConfigStructure.SystemChannel.CONTACT_CHANNEL);
		}

		if (hasChannelId && channel == null) {
			this.logger.warn("Contact channel {} not found; skipping contact list", channelId);
		}

		if (channel != null) {
			List<List<MessageEmbed>> payloads = this.buildPayloads(this.directoryRepository.findAll());
			List<Message> existing = this.findOwnMessages(channel);
			this.syncMessages(channel, existing, payloads);
		}
	}

	private List<Message> findOwnMessages(TextChannel channel) {
		long selfId = this.bot.getJda().getSelfUser().getIdLong();
		List<Message> history = channel.getHistory().retrievePast(HISTORY_SCAN_LIMIT).complete();
		List<Message> own = new ArrayList<>();

		for (Message message : history) {
			boolean isOwn = (message.getAuthor().getIdLong() == selfId);
			if (isOwn) {
				own.add(message);
			}
		}

		// History comes newest first; the list reads top to bottom.
		Collections.reverse(own);
		return own;
	}

	private void syncMessages(TextChannel channel, List<Message> existing, List<List<MessageEmbed>> payloads) {
		for (int i = 0; i < payloads.size(); i = i + 1) {
			boolean canEdit = (i < existing.size());
			if (canEdit) {
				existing.get(i).editMessageEmbeds(payloads.get(i)).complete();
			}
			if (!canEdit) {
				channel.sendMessageEmbeds(payloads.get(i)).complete();
			}
		}

		for (int i = payloads.size(); i < existing.size(); i = i + 1) {
			existing.get(i).delete().complete();
		}
	}

	private List<List<MessageEmbed>> buildPayloads(List<DirectoryEntry> entries) {
		List<MessageEmbed> embeds = new ArrayList<>();

		for (DirectoryCategory category : DirectoryCategory.values()) {
			List<DirectoryEntry> inCategory = new ArrayList<>();
			for (DirectoryEntry entry : entries) {
				boolean matches = (DirectoryCategory.fromString(entry.getCategory()) == category);
				if (matches) {
					inCategory.add(entry);
				}
			}
			inCategory.sort(Comparator
					.comparing((DirectoryEntry e) -> e.getLastName(), String.CASE_INSENSITIVE_ORDER)
					.thenComparing(e -> e.getFirstName() == null ? "" : e.getFirstName(),
							String.CASE_INSENSITIVE_ORDER));

			if (!inCategory.isEmpty()) {
				embeds.addAll(this.buildCategoryEmbeds(category, inCategory));
			}
		}

		if (embeds.isEmpty()) {
			embeds.add(new EmbedBuilder()
					.setTitle("📇 Annuaire")
					.setColor(EMBED_COLOR)
					.setDescription("L'annuaire est vide pour le moment.")
					.build());
		}

		// Stamp the last embed so readers know how fresh the list is.
		int lastIndex = embeds.size() - 1;
		embeds.set(lastIndex, new EmbedBuilder(embeds.get(lastIndex))
				.setFooter("Dernière mise à jour")
				.setTimestamp(Instant.now())
				.build());

		return this.packIntoMessages(embeds);
	}

	private List<MessageEmbed> buildCategoryEmbeds(DirectoryCategory category, List<DirectoryEntry> entries) {
		List<MessageEmbed> embeds = new ArrayList<>();
		String baseTitle = category.getIcon() + " " + category.getDisplayName() + "s (" + entries.size() + ")";
		StringBuilder description = new StringBuilder();

		for (DirectoryEntry entry : entries) {
			String line = this.formatLine(entry);
			boolean overflows = (description.length() + line.length() + 1 > MAX_DESCRIPTION_LENGTH);
			if (overflows) {
				embeds.add(this.buildEmbed(embeds.isEmpty() ? baseTitle : baseTitle + " (suite)", description));
				description = new StringBuilder();
			}
			if (!description.isEmpty()) {
				description.append("\n");
			}
			description.append(line);
		}

		embeds.add(this.buildEmbed(embeds.isEmpty() ? baseTitle : baseTitle + " (suite)", description));
		return embeds;
	}

	private MessageEmbed buildEmbed(String title, StringBuilder description) {
		return new EmbedBuilder()
				.setTitle(title)
				.setColor(EMBED_COLOR)
				.setDescription(description.toString())
				.build();
	}

	private String formatLine(DirectoryEntry entry) {
		StringBuilder line = new StringBuilder();
		line.append("**").append(entry.getLastName()).append("**");

		boolean hasFirstName = (entry.getFirstName() != null && !entry.getFirstName().isEmpty());
		if (hasFirstName) {
			line.append(" ").append(entry.getFirstName());
		}

		line.append(" · `").append(entry.getEmail()).append("`");

		boolean hasDiscordUser = (entry.getDiscordUserId() != null);
		if (hasDiscordUser) {
			line.append(" · <@").append(entry.getDiscordUserId()).append(">");
		}

		boolean hasDescription = (entry.getDescription() != null && !entry.getDescription().isEmpty());
		if (hasDescription) {
			String description = entry.getDescription().replace("\n", " ");
			boolean isTooLong = (description.length() > MAX_LINE_DESCRIPTION_LENGTH);
			if (isTooLong) {
				description = description.substring(0, MAX_LINE_DESCRIPTION_LENGTH) + "…";
			}
			line.append("\n*").append(description).append("*");
		}

		return line.toString();
	}

	private List<List<MessageEmbed>> packIntoMessages(List<MessageEmbed> embeds) {
		List<List<MessageEmbed>> messages = new ArrayList<>();
		List<MessageEmbed> current = new ArrayList<>();
		int currentLength = 0;

		for (MessageEmbed embed : embeds) {
			int length = embed.getLength();
			boolean isFull = (current.size() >= MAX_EMBEDS_PER_MESSAGE || currentLength + length > MAX_MESSAGE_LENGTH);
			if (isFull && !current.isEmpty()) {
				messages.add(current);
				current = new ArrayList<>();
				currentLength = 0;
			}
			current.add(embed);
			currentLength = currentLength + length;
		}

		if (!current.isEmpty()) {
			messages.add(current);
		}

		return messages;
	}
}
