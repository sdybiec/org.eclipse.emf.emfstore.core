/*
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package com.humanfactor.emf.bindery.benchmark.tests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.edit.command.AddCommand;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;

import com.humanfactor.emf.bindery.core.EDocument;
import com.humanfactor.emf.bindery.examples.library.Author;
import com.humanfactor.emf.bindery.examples.library.Book;
import com.humanfactor.emf.bindery.examples.library.Library;
import com.humanfactor.emf.bindery.examples.library.LibraryFactory;
import com.humanfactor.emf.bindery.examples.library.LibraryPackage;

/** The library every store gets, and the edits made to it. Both depend only on their arguments. */
final class Model {

	private static final String[] WORDS = ("the of a history river winter letters garden city night stone journey "
			+ "memory house glass north light song winterbourne atlas small quiet last island road").split(" ");

	private Model() {
	}

	/** @return a library of the given number of elements: four books to each author, one or two authors to a book */
	static Library create(String name, int elements) {
		Random random = new Random(elements);
		Library library = LibraryFactory.eINSTANCE.createLibrary();
		library.setName(name);
		int authors = Math.max(1, (elements - 1) / 5);
		for (int i = 0; i < authors; i++) {
			Author author = LibraryFactory.eINSTANCE.createAuthor();
			author.setName("Author " + i);
			library.getAuthors().add(author);
		}
		for (int i = 0; i < elements - 1 - authors; i++) {
			Book book = book("b" + i, random);
			book.getAuthors().add(library.getAuthors().get(random.nextInt(authors)));
			if (random.nextInt(3) == 0) {
				Author second = library.getAuthors().get(random.nextInt(authors));
				if (!book.getAuthors().contains(second)) {
					book.getAuthors().add(second);
				}
			}
			library.getBooks().add(book);
		}
		return library;
	}

	private static Book book(String isbn, Random random) {
		Book book = LibraryFactory.eINSTANCE.createBook();
		book.setIsbn(isbn);
		book.setTitle(words(random, 4));
		book.setYear(1800 + random.nextInt(225));
		book.setSummary(words(random, 30));
		return book;
	}

	private static String words(Random random, int count) {
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < count; i++) {
			text.append(i == 0 ? "" : " ").append(WORDS[random.nextInt(WORDS.length)]);
		}
		return text.toString();
	}

	/**
	 * Makes changes one command at a time, as a user would.
	 *
	 * @param mixed titles, summaries, years, new books, author links and moves; else only titles
	 * @param slot and {@code slots}: only every slots-th book is changed, so users with different slots don't conflict
	 */
	static void edit(EDocument document, boolean mixed, int count, long seed, int slot, int slots) {
		Random random = new Random(seed);
		Library library = (Library) document.getRoot();
		EditingDomain domain = document.getEditingDomain();
		LibraryPackage p = LibraryPackage.eINSTANCE;
		List<Book> mine = new ArrayList<>();
		for (Book book : library.getBooks()) {
			if (book.getIsbn().startsWith("b") && Integer.parseInt(book.getIsbn().substring(1)) % slots == slot) {
				mine.add(book);
			}
		}
		for (int i = 0; i < count; i++) {
			Book book = mine.get(random.nextInt(mine.size()));
			String unique = " " + seed + "." + i;
			Command command = switch (mixed ? i % 10 : 0) {
			case 5, 6 -> SetCommand.create(domain, book, p.getBook_Summary(), words(random, 30) + unique);
			case 7 -> {
				Book added = book("n" + seed + "." + i, random);
				added.getAuthors().add(anyAuthor(library, random));
				yield new AddCommand(domain, library, p.getLibrary_Books(), added);
			}
			case 8 -> {
				Author author = anyAuthor(library, random);
				yield book.getAuthors().contains(author)
						? SetCommand.create(domain, book, p.getBook_Title(), words(random, 4) + unique)
						: new AddCommand(domain, book, p.getBook_Authors(), author);
			}
			case 9 -> new MoveCommand(domain, library, p.getLibrary_Books(), book,
					(library.getBooks().indexOf(book) + 1 + random.nextInt(library.getBooks().size() - 1))
							% library.getBooks().size());
			default -> SetCommand.create(domain, book, p.getBook_Title(), words(random, 4) + unique);
			};
			if (!command.canExecute()) {
				throw new IllegalStateException("Edit " + i + " can't be executed: " + command);
			}
			domain.getCommandStack().execute(command);
		}
	}

	private static Author anyAuthor(Library library, Random random) {
		return library.getAuthors().get(random.nextInt(library.getAuthors().size()));
	}

	/**
	 * @return digests of the content without the order of lists, of the order of the books, of the authors of each
	 *         book, and of the books of each author, which is the opposite reference
	 */
	static String digest(Library library) {
		List<String> content = new ArrayList<>();
		List<String> authorsOfBooks = new ArrayList<>();
		List<String> booksOfAuthors = new ArrayList<>();
		for (Book book : library.getBooks()) {
			List<String> authors = book.getAuthors().stream().map(Author::getName).toList();
			content.add("B|" + book.getIsbn() + "|" + book.getTitle() + "|" + book.getYear() + "|" + book.getSummary()
					+ "|" + sorted(authors));
			authorsOfBooks.add(book.getIsbn() + "|" + authors);
		}
		for (Author author : library.getAuthors()) {
			List<String> books = author.getBooks().stream().map(Book::getIsbn).toList();
			content.add("A|" + author.getName() + "|" + sorted(books));
			booksOfAuthors.add(author.getName() + "|" + books);
		}
		return hash(library.getName() + sorted(content)) + " "
				+ hash(library.getBooks().stream().map(Book::getIsbn).toList().toString()) + " "
				+ hash(sorted(authorsOfBooks)) + " " + hash(sorted(booksOfAuthors));
	}

	private static String hash(String text) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash, 0, 8);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String sorted(List<String> parts) {
		return parts.stream().sorted().toList().toString();
	}
}
