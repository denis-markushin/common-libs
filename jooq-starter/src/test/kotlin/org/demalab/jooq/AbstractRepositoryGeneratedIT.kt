package org.demalab.jooq

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.jooq.CloseableDSLContext
import org.jooq.DSLContext
import org.jooq.TableField
import org.jooq.UniqueKey
import org.jooq.impl.DSL
import org.jooq.impl.DefaultDataType
import org.jooq.impl.Internal
import org.jooq.impl.SQLDataType
import org.jooq.impl.TableImpl
import org.jooq.impl.UpdatableRecordImpl
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.UUID

/**
 * Record of the article table, declared the way jOOQ generates it.
 */
class ArticleRecord : UpdatableRecordImpl<ArticleRecord>(ArticleTable.ARTICLE)

/**
 * Table with a stored generated column, declared the way the open source jOOQ code generator
 * declares it: nothing in the field marks the column as generated.
 */
class ArticleTable : TableImpl<ArticleRecord>(DSL.name("article")) {

    val ID: TableField<ArticleRecord, UUID?> = createField(DSL.name("id"), SQLDataType.UUID.nullable(false), this, "")
    val TITLE: TableField<ArticleRecord, String?> = createField(DSL.name("title"), SQLDataType.CLOB, this, "")
    val SEARCH: TableField<ArticleRecord, Any?> = createField(DSL.name("search"), DefaultDataType.getDefaultDataType("\"pg_catalog\".\"tsvector\""), this, "")

    override fun getRecordType(): Class<ArticleRecord> = ArticleRecord::class.java

    override fun getPrimaryKey(): UniqueKey<ArticleRecord> = Internal.createUniqueKey(this, DSL.name("article_pkey"), arrayOf(ID), true)

    companion object {
        val ARTICLE = ArticleTable()
    }
}

/**
 * PostgreSQL of the generated column tests, started on first use and gone with the JVM.
 */
object ArticleBase {

    private val postgres by lazy { PostgreSQLContainer("postgres:15-alpine").apply { start() } }

    val dsl: CloseableDSLContext by lazy {
        DSL.using(postgres.jdbcUrl, postgres.username, postgres.password).also {
            it.execute("create table article (id uuid primary key, title text, search tsvector generated always as (to_tsvector('simple', coalesce(title, ''))) stored)")
        }
    }
}

/**
 * Verifies that [AbstractRepository.upsert] leaves generated columns out of the update on conflict.
 */
class AbstractRepositoryGeneratedIT {

    private class ArticleRepo(
        context: DSLContext,
    ) : AbstractRepository<ArticleTable, ArticleRecord>(ArticleTable.ARTICLE) {

        init {
            dsl = context
        }
    }

    private fun article(id: UUID, title: String): ArticleRecord =
        ArticleRecord().apply {
            set(ArticleTable.ARTICLE.ID, id)
            set(ArticleTable.ARTICLE.TITLE, title)
        }

    @Test
    fun `upsert updates a row of a table with a generated column`() {
        val id = UUID.randomUUID()
        val repo = ArticleRepo(ArticleBase.dsl)
        val title = "raspisanie-${UUID.randomUUID()}"
        repo.upsert(article(id, "bilet-${UUID.randomUUID()}"))
        assertThat(repo.upsert(article(id, title)).record.get(ArticleTable.ARTICLE.TITLE), "upsert did not update the row with a generated column").isEqualTo(title)
    }
}
