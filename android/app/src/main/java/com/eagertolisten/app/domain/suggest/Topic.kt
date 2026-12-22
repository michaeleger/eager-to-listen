package com.eagertolisten.app.domain.suggest

/**
 * Something a listener can ask for. [keywords] are looked for in titles and notes (a trailing * matches
 * any word ending); [categories] are the Podcast Index categories that belong to it, in lower case.
 */
data class Topic(val id: String, val label: String, val keywords: List<String>, val categories: List<String> = emptyList()) {
    val matcher: TopicMatcher by lazy { TopicMatcher(id, keywords, categories) }

    /** Mid-sentence, as in "Matches your interest in true crime". */
    val inSentence: String get() = if (isCustom || label.take(2).all { it.isUpperCase() }) label else label.replaceFirstChar { it.lowercase() }

    val isCustom: Boolean get() = id.startsWith(CUSTOM_PREFIX)

    companion object {
        private const val CUSTOM_PREFIX = "my:"
        const val MAX_CUSTOM_LENGTH = 40

        /** A topic the listener typed, e.g. "beekeeping". Null when there's nothing to search for. */
        fun custom(typed: String): Topic? {
            val label = typed.replace(Regex("[^\\p{L}\\p{N}'&+.\\- ]"), " ").replace(Regex("\\s+"), " ").trim().take(MAX_CUSTOM_LENGTH).trim()
            if (label.none { it.isLetterOrDigit() }) return null
            return Topic(CUSTOM_PREFIX + label.lowercase(), label, listOf(label.lowercase()))
        }

        fun byId(id: String): Topic? =
            BUILT_IN.firstOrNull { it.id == id } ?: if (id.startsWith(CUSTOM_PREFIX)) custom(id.removePrefix(CUSTOM_PREFIX)) else null

        val BUILT_IN: List<Topic> = listOf(
            topic("health", "Health & fitness", "health, healthy, fitness, exercise*, workout*, wellness, nutrition*, sleep, running", "health, fitness, nutrition, medicine, running"),
            topic("mind", "Mind & self-improvement", "psychology, psychologist*, mindset, mindfulness, habit*, motivation*, anxiety, self improvement, self help, personal growth", "mental, self improvement"),
            topic("science", "Science", "science, scientist*, physics, physicist*, biology, biologist*, chemistry, astronomy, neuroscience, evolution", "science, physics, chemistry, astronomy, natural"),
            topic("technology", "Technology", "technology, tech, software, programming, programmer*, developer*, cybersecurity, artificial intelligence, open source, gadget*", "technology"),
            topic("history", "History", "history, historian*, historical, ancient, medieval, empire*, world war, civil war, archaeology", "history"),
            topic("true_crime", "True crime", "true crime, murder*, serial killer*, cold case*, homicide*, unsolved", "true crime"),
            topic("business", "Business & careers", "business, entrepreneur*, startup*, leadership, marketing, founder*, ceo*, career*", "business, entrepreneurship, management, marketing, careers"),
            topic("money", "Money & investing", "investing, investor*, personal finance, stock market, real estate, retirement, economy, economics, economist*", "investing"),
            topic("news", "News", "news, headlines, current events, journalism, journalist*", "news"),
            topic("politics", "Politics", "politics, political, election*, congress, senate, president*, democracy, policy, supreme court", "politics, government"),
            topic("society", "Society & culture", "culture, cultural, society, community, documentary, identity", "society, culture, documentary"),
            topic("comedy", "Comedy", "comedy, comedian*, funny, hilarious, stand up, standup, improv", "comedy, stand-up, improv"),
            topic("sports", "Sports", "sports, football, basketball, baseball, soccer, hockey, golf, nfl, nba, mlb, nhl, ufc, olympic*", "sports, football, basketball, soccer, hockey, baseball, golf, wrestling, tennis, cricket, rugby"),
            topic("arts", "Arts & design", "art, artist*, design, designer*, painting, photography, fashion, theater, theatre, architecture", "arts, visual, performing, design, fashion"),
            topic("books", "Books & writing", "book*, author*, novel*, literature, literary, writer*, writing, poetry", "books"),
            topic("music", "Music", "music, musician*, album*, song*, songwriter*, band, guitar, jazz, hip hop", "music"),
            topic("film_tv", "Film & TV", "movie*, film*, cinema, tv show*, television, director*, actor*, actress*, netflix, hollywood", "film, tv"),
            topic("stories", "Stories & fiction", "story, stories, storytelling, audio drama, fiction, sci fi, horror", "fiction, drama, stories"),
            topic("learning", "Learning & languages", "education, teacher*, school*, learn, learning, language learning, grammar, university", "education, language, learning, courses"),
            topic("religion", "Religion & spirituality", "faith, church, bible, christian*, jesus, prayer, spiritual*, theology, gospel, buddhis*, islam*, jewish", "religion, spirituality, christianity, judaism, islam, buddhism, hinduism"),
            topic("philosophy", "Philosophy & ideas", "philosophy, philosopher*, ethics, stoic*, consciousness, big ideas", "philosophy"),
            topic("food", "Food & drink", "food, cooking, chef*, recipe*, restaurant*, wine, coffee, beer, baking", "food"),
            topic("travel", "Travel & places", "travel*, adventure*, destination*, backpacking, road trip*, expat*", "travel, places"),
            topic("family", "Parenting & family", "parent*, parenting, mom*, dad*, motherhood, fatherhood, pregnan*, family", "family, parenting"),
            topic("games", "Games & hobbies", "video game*, gaming, gamer*, board game*, dungeons and dragons, hobby, hobbies, crafts, knitting", "games, video games, hobbies, crafts"),
            topic("nature", "Nature & outdoors", "nature, wildlife, animal*, climate, environment*, ocean*, hiking, camping, birds, dogs", "nature, wilderness, animals, earth, pets"),
            topic("home", "Home & garden", "home improvement, diy, renovation*, garden*, houseplant*, interior design, woodworking", "home, garden")
        )

        private fun topic(id: String, label: String, keywords: String, categories: String) =
            Topic(id, label, keywords.split(',').map { it.trim() }, categories.split(',').map { it.trim() })
    }
}
